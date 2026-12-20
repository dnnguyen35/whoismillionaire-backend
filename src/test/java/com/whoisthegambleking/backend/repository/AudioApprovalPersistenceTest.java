package com.whoisthegambleking.backend.repository;

import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AdvisorResponse;
import com.whoisthegambleking.backend.entity.AudioAsset;
import com.whoisthegambleking.backend.entity.AudioPublication;
import com.whoisthegambleking.backend.support.AudioFlowSupport;
import com.whoisthegambleking.backend.support.AudioUploadTicketFixtures;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.DriverManager;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AudioApprovalPersistenceTest extends AudioFlowSupport {
    @Autowired private AudioPublicationRepository publications;

    @Test void populatedV21UpgradeAddsNoPublicationAndPreservesAllExistingDataAndHistory() throws Exception {
        String url = "jdbc:h2:mem:audio-publication-upgrade-"+UUID.randomUUID();
        try (var connection = DriverManager.getConnection(url,"sa","")) {
            var flyway = Flyway.configure().dataSource(url,"sa","")
                    .locations("classpath:db/migration/common","classpath:db/migration/h2").target("21").cleanDisabled(true).load();
            flyway.migrate();
            var db = new JdbcTemplate(new DriverManagerDataSource(url,"sa",""));
            var fixture = new AudioUploadTicketFixtures(db,NOW); fixture.seedV20();
            var before = fixture.snapshot(); var history = fixture.history();
            var upgrade = Flyway.configure().configuration(flyway.getConfiguration()).target("22").load();
            assertThat(upgrade.migrate().migrationsExecuted).isEqualTo(1);
            assertThat(db.queryForObject("SELECT COUNT(*) FROM audio_publications",Integer.class)).isZero();
            var after = fixture.snapshot(); after.remove("AUDIO_PUBLICATIONS");
            assertThat(after).isEqualTo(before);
            assertThat(fixture.history().subList(0,history.size())).isEqualTo(history);
            assertThat(db.queryForObject("SELECT id FROM audio_assets",UUID.class)).isEqualTo(fixture.legacyAsset);
            assertThat(upgrade.migrate().migrationsExecuted).isZero(); upgrade.validate();
        }
    }

    @Test void committedSelectionReplacesOnlyPointerAndClearRetainsRevisionAndHistory() {
        UUID first = content.legacyAsset; UUID second = content.asset(content.id(),content.owner,content.response);
        approveFixture(first); approveFixture(second);
        var before = jdbc.queryForList("SELECT * FROM audio_assets ORDER BY id");
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var publication = publications.saveAndFlush(new AudioPublication(entities.getReference(AdvisorResponse.class,content.response),
                    entities.getReference(Account.class,content.owner),NOW));
            assertThat(publication.getRevision()).isZero();
            publication.publish(entities.find(AudioAsset.class,first),entities.getReference(Account.class,content.owner),NOW);
            publications.flush(); assertThat(publication.getRevision()).isEqualTo(1);
        });
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var publication = publications.lockCurrent(content.response).orElseThrow();
            assertThat(publication.getAsset().getId()).isEqualTo(first);
            publication.publish(entities.find(AudioAsset.class,second),entities.getReference(Account.class,content.otherOwner),NOW.plusSeconds(1));
        });
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var publication = publications.lockCurrent(content.response).orElseThrow();
            assertThat(publication.getRevision()).isEqualTo(2);
            assertThat(publication.getAsset().getId()).isEqualTo(second);
            assertThat(publication.getUpdatedByAccount().getId()).isEqualTo(content.otherOwner);
            publication.clear(entities.getReference(Account.class,content.owner),NOW.plusSeconds(2));
        });
        var row = jdbc.queryForMap("SELECT * FROM audio_publications WHERE id=?",content.response);
        assertThat(row.get("AUDIO_ASSET_ID")).isNull(); assertThat(row.get("REVISION")).isEqualTo(3L);
        assertThat(jdbc.queryForList("SELECT * FROM audio_assets ORDER BY id")).isEqualTo(before);
    }

    @Test void databaseRejectsCrossResponsePointerAndDuplicateSelectionRow() {
        UUID other = content.asset(content.id(),content.owner,content.otherResponse);
        jdbc.update("INSERT INTO audio_publications(id,updated_by_account_id,created_at,updated_at) VALUES (?,?,?,?)",
                content.response,content.owner,NOW,NOW);
        assertThatThrownBy(() -> jdbc.update("UPDATE audio_publications SET audio_asset_id=? WHERE id=?",other,content.response))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("INSERT INTO audio_publications(id,updated_by_account_id,created_at,updated_at) VALUES (?,?,?,?)",
                content.response,content.owner,NOW,NOW)).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audio_publications",Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForMap("SELECT * FROM audio_publications WHERE id=?",content.response).get("AUDIO_ASSET_ID")).isNull();
    }

    @Test void rollbackDoesNotLeaveASelectionRowOrAlterLegacyAsset() {
        var before = snapshot();
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            publications.saveAndFlush(new AudioPublication(entities.getReference(AdvisorResponse.class,content.response),
                    entities.getReference(Account.class,content.owner),NOW));
            tx.setRollbackOnly();
        });
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void writeLockRefreshesPreviouslyLoadedSelectionAndRevision() {
        UUID second = content.asset(content.id(),content.owner,content.response);
        approveFixture(content.legacyAsset); approveFixture(second);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var publication = publications.saveAndFlush(new AudioPublication(entities.getReference(AdvisorResponse.class,content.response),
                    entities.getReference(Account.class,content.owner),NOW));
            publication.publish(entities.find(AudioAsset.class,content.legacyAsset),entities.getReference(Account.class,content.owner),NOW);
        });
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var stale = publications.findByResponseId(content.response).orElseThrow();
            assertThat(stale.getAsset().getId()).isEqualTo(content.legacyAsset);
            try (var writer = entities.getEntityManagerFactory().createEntityManager()) {
                writer.getTransaction().begin();
                writer.find(AudioPublication.class,content.response).publish(writer.find(AudioAsset.class,second),
                        writer.getReference(Account.class,content.owner),NOW.plusSeconds(1));
                writer.getTransaction().commit();
            }
            assertThat(stale.getAsset().getId()).isEqualTo(content.legacyAsset);
            var refreshed = publications.lockCurrent(content.response).orElseThrow();
            assertThat(refreshed).isSameAs(stale); assertThat(refreshed.getAsset().getId()).isEqualTo(second);
            assertThat(refreshed.getRevision()).isEqualTo(2);
        });
    }

    private void approveFixture(UUID id) {
        jdbc.update("UPDATE audio_assets SET status='APPROVED',approved_by_account_id=?,approved_at=? WHERE id=?",content.owner,NOW,id);
    }
}
