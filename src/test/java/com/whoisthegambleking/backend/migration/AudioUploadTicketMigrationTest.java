package com.whoisthegambleking.backend.migration;

import com.whoisthegambleking.backend.support.AudioUploadTicketFixtures;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Types;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AudioUploadTicketMigrationTest {
    private Connection connection;
    private JdbcTemplate jdbc;
    private Flyway flyway;
    private AudioUploadTicketFixtures fixture;

    @BeforeEach
    void populatedV20() throws Exception {
        String url = "jdbc:h2:mem:audio-ticket-migration-" + UUID.randomUUID();
        connection = DriverManager.getConnection(url, "sa", "");
        jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
        flyway = Flyway.configure().dataSource(url, "sa", "").locations("classpath:db/migration/common", "classpath:db/migration/h2")
                .target("21").cleanDisabled(true).load();
        Flyway.configure().configuration(flyway.getConfiguration()).target("20").load().migrate();
        fixture = new AudioUploadTicketFixtures(jdbc, Instant.parse("2026-12-09T04:00:00Z"));
        fixture.seedV20();
    }

    @AfterEach void dispose() throws Exception { if (connection != null) connection.close(); }

    @Test
    void populatedUpgradePreservesAllOldRowsChecksumsAndLegacyLocationAbsence() throws Exception {
        var before = fixture.snapshot(); var history = fixture.history();
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(1);
        var after = fixture.snapshot();
        assertThat(after.remove("AUDIO_UPLOAD_TICKETS")).isEmpty();
        assertThat(after.remove("AUDIO_ASSET_LOCATIONS")).isEmpty();
        assertThat(after).isEqualTo(before);
        assertThat(fixture.history()).hasSize(history.size() + 1).containsAll(history);
        assertThat(jdbc.queryForObject("SELECT id FROM audio_assets", UUID.class).version()).isEqualTo(4);
        for (String column : List.of("CREATED_AT", "EXPIRES_AT", "COMPLETED_AT")) {
            try (var metadata = connection.getMetaData().getColumns(null, "PUBLIC", "AUDIO_UPLOAD_TICKETS", column)) {
                assertThat(metadata.next()).isTrue();
                assertThat(metadata.getInt("DATA_TYPE")).isEqualTo(Types.TIMESTAMP_WITH_TIMEZONE);
            }
        }
        var migrated = fixture.snapshot(); var migratedHistory = fixture.history();
        assertThat(flyway.migrate().migrationsExecuted).isZero();
        assertThat(fixture.snapshot()).isEqualTo(migrated);
        assertThat(fixture.history()).isEqualTo(migratedHistory);
        flyway.validate();
    }

    @Test
    void freshDatabaseSeedsNeitherTicketsNorLocations() throws Exception {
        String url = "jdbc:h2:mem:audio-ticket-fresh-" + UUID.randomUUID();
        try (var fresh = DriverManager.getConnection(url, "sa", "")) {
            Flyway.configure().dataSource(url, "sa", "").locations("classpath:db/migration/common", "classpath:db/migration/h2")
                    .cleanDisabled(true).load().migrate();
            var empty = new JdbcTemplate(new SingleConnectionDataSource(fresh, true));
            for (String table : List.of("audio_upload_tickets", "audio_asset_locations", "audio_assets", "accounts")) {
                assertThat(empty.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class)).isZero();
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"status='OTHER'", "status='COMPLETED'", "completed_at=created_at",
            "expires_at=created_at", "revision=-1", "staging_key='staging/other.mp3'", "endpoint=' '", "bucket=''"})
    void invalidPendingMetadataCannotChangeRows(String change) {
        flyway.migrate();
        UUID ticket = fixture.ticket(fixture.id(), fixture.owner, fixture.family, fixture.response);
        var before = fixture.snapshot();
        assertThatThrownBy(() -> jdbc.update("UPDATE audio_upload_tickets SET " + change + " WHERE id=?", ticket))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(fixture.snapshot()).isEqualTo(before);
    }

    @Test
    void requiredColumnsAndForeignKeysRejectNullOrMissingReferences() {
        flyway.migrate();
        UUID ticket = fixture.ticket(fixture.id(), fixture.owner, fixture.family, fixture.response);
        var before = fixture.snapshot();
        for (String column : List.of("uploaded_by_account_id", "auth_session_id", "advisor_response_id", "request_id",
                "endpoint", "bucket", "staging_key", "status", "created_at", "expires_at", "revision")) {
            assertThatThrownBy(() -> jdbc.update("UPDATE audio_upload_tickets SET " + column + "=NULL WHERE id=?", ticket))
                    .isInstanceOf(DataIntegrityViolationException.class);
        }
        for (String column : List.of("uploaded_by_account_id", "auth_session_id", "advisor_response_id")) {
            assertThatThrownBy(() -> jdbc.update("UPDATE audio_upload_tickets SET " + column + "=? WHERE id=?", fixture.id(), ticket))
                    .isInstanceOf(DataIntegrityViolationException.class);
        }
        assertThat(fixture.snapshot()).isEqualTo(before);
    }

    @Test
    void replayIsScopedToUploaderAndReferencedRowsCannotBeDeleted() {
        flyway.migrate();
        UUID request = fixture.id();
        fixture.ticket(request, fixture.owner, fixture.family, fixture.response);
        var before = fixture.snapshot();
        assertThatThrownBy(() -> fixture.ticket(request, fixture.owner, fixture.family, fixture.otherResponse))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(fixture.snapshot()).isEqualTo(before);
        fixture.ticket(request, fixture.otherOwner, fixture.otherFamily, fixture.response);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audio_upload_tickets", Integer.class)).isEqualTo(2);
        var committed = fixture.snapshot();
        assertThatThrownBy(() -> jdbc.update("DELETE FROM auth_sessions WHERE id=?", fixture.family)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("DELETE FROM advisor_responses WHERE id=?", fixture.response)).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(fixture.snapshot()).isEqualTo(committed);
    }

    @Test
    void completedResultRequiresExactOwnerResponseLocationAndUniqueAsset() {
        flyway.migrate();
        UUID ticket = fixture.ticket(fixture.id(), fixture.owner, fixture.family, fixture.response);
        // A historical asset with unknown location cannot silently become an R2 result.
        rejectCompletion(ticket, fixture.legacyAsset);
        UUID wrongOwner = fixture.asset(fixture.id(), fixture.otherOwner, fixture.response); fixture.location(wrongOwner);
        rejectCompletion(ticket, wrongOwner);
        UUID wrongResponse = fixture.asset(fixture.id(), fixture.owner, fixture.otherResponse); fixture.location(wrongResponse);
        rejectCompletion(ticket, wrongResponse);
        UUID correct = fixture.asset(fixture.id(), fixture.owner, fixture.response); fixture.location(correct);
        jdbc.update("UPDATE audio_asset_locations SET bucket='different-bucket' WHERE id=?", correct);
        rejectCompletion(ticket, correct);
        jdbc.update("UPDATE audio_asset_locations SET bucket=? WHERE id=?", AudioUploadTicketFixtures.BUCKET, correct);
        complete(ticket, correct);
        UUID duplicate = fixture.ticket(fixture.id(), fixture.owner, fixture.family, fixture.response);
        rejectCompletion(duplicate, correct);
        var before = fixture.snapshot();
        for (String change : List.of("completed_asset_id=NULL", "completed_at=NULL", "completed_at=expires_at",
                "completed_at=created_at - INTERVAL '1' SECOND", "status='PENDING'")) {
            assertThatThrownBy(() -> jdbc.update("UPDATE audio_upload_tickets SET " + change + " WHERE id=?", ticket))
                    .isInstanceOf(DataIntegrityViolationException.class);
        }
        assertThatThrownBy(() -> jdbc.update("DELETE FROM audio_asset_locations WHERE id=?", correct)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("DELETE FROM audio_assets WHERE id=?", correct)).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(fixture.snapshot()).isEqualTo(before);
    }

    @Test
    void locationRequiresExistingAssetPrivateProviderAndNonblankAddress() {
        flyway.migrate();
        var before = fixture.snapshot();
        assertThatThrownBy(() -> fixture.location(fixture.id())).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(fixture.snapshot()).isEqualTo(before);
        fixture.location(fixture.legacyAsset);
        before = fixture.snapshot();
        for (String change : List.of("provider='PUBLIC'", "provider=NULL", "endpoint=' '", "bucket=''", "created_at=NULL")) {
            assertThatThrownBy(() -> jdbc.update("UPDATE audio_asset_locations SET " + change + " WHERE id=?", fixture.legacyAsset))
                    .isInstanceOf(DataIntegrityViolationException.class);
        }
        assertThatThrownBy(() -> fixture.location(fixture.legacyAsset)).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(fixture.snapshot()).isEqualTo(before);
    }

    @Test
    void lateRejectedCompletionRollsBackTicketAssetAndLocation() throws Exception {
        flyway.migrate(); var before = fixture.snapshot(); var history = fixture.history();
        connection.setAutoCommit(false);
        try {
            UUID ticket = fixture.ticket(fixture.id(), fixture.owner, fixture.family, fixture.response);
            UUID asset = fixture.asset(fixture.id(), fixture.owner, fixture.response); fixture.location(asset);
            assertThatThrownBy(() -> jdbc.update("UPDATE audio_upload_tickets SET status='COMPLETED',completed_asset_id=?,completed_at=expires_at WHERE id=?", asset, ticket))
                    .isInstanceOf(DataIntegrityViolationException.class);
        } finally { connection.rollback(); connection.setAutoCommit(true); }
        assertThat(fixture.snapshot()).isEqualTo(before);
        assertThat(fixture.history()).isEqualTo(history);
    }

    private void complete(UUID ticket, UUID asset) {
        jdbc.update("UPDATE audio_upload_tickets SET status='COMPLETED',completed_asset_id=?,completed_at=created_at WHERE id=?", asset, ticket);
    }

    private void rejectCompletion(UUID ticket, UUID asset) {
        var before = fixture.snapshot();
        assertThatThrownBy(() -> complete(ticket, asset)).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(fixture.snapshot()).isEqualTo(before);
    }
}
