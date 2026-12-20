package com.whoisthegambleking.backend.service;

import com.github.f4b6a3.uuid.UuidCreator;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.PasswordMailOutbox;
import com.whoisthegambleking.backend.entity.PasswordResetToken;
import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.support.TransactionTemplate;
import java.sql.DriverManager;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PasswordRecoveryPersistenceTest extends AuthenticationHttpSupport {
    private UUID accountId() throws Exception {
        register();
        return jdbc.queryForObject("SELECT id FROM accounts", UUID.class);
    }

    private UUID[] insertPair(UUID accountId) {
        return new TransactionTemplate(transactions).execute(tx -> {
            var token = new PasswordResetToken(entities.find(Account.class, accountId), "a".repeat(64), NOW, NOW.plusSeconds(900));
            var mail = new PasswordMailOutbox(token, "ciphertext-fixture", NOW);
            entities.persist(token); entities.persist(mail); entities.flush(); entities.clear();
            var reloaded = entities.find(PasswordMailOutbox.class, mail.getId());
            assertThat(reloaded.getResetToken().getAccount().getId()).isEqualTo(accountId);
            assertThat(reloaded.getEncryptedCredential()).isEqualTo("ciphertext-fixture");
            assertThat(reloaded.getNextAttemptAt()).isEqualTo(NOW);
            assertThat(reloaded.getId().version()).isEqualTo(7);
            assertThat(reloaded.getResetToken().getId().version()).isEqualTo(7);
            return new UUID[]{token.getId(), mail.getId()};
        });
    }

    @Test void realRoundTripAndCallerRollbackPreserveHashAndEncryptedMetadataOnly() throws Exception {
        UUID accountId = accountId(); insertPair(accountId); var before = snapshot();
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var token = new PasswordResetToken(entities.find(Account.class, accountId), "b".repeat(64), NOW, NOW.plusSeconds(900));
            entities.persist(token); entities.flush(); tx.setRollbackOnly();
        });
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest
    @ValueSource(strings = {"duplicate-hash", "expiry", "missing-account", "attempts", "missing-cipher", "delete-account"})
    void realConstraintsRejectInvalidWritesWithoutChangingData(String scenario) throws Exception {
        UUID accountId = accountId(); UUID[] ids = insertPair(accountId); var before = snapshot();
        assertThatThrownBy(() -> {
            switch (scenario) {
                case "duplicate-hash" -> jdbc.update("INSERT INTO password_reset_tokens(id,account_id,credential_hash,created_at,expires_at) SELECT ?,account_id,credential_hash,created_at,expires_at FROM password_reset_tokens", UuidCreator.getTimeOrderedEpoch(NOW));
                case "expiry" -> jdbc.update("UPDATE password_reset_tokens SET expires_at=created_at WHERE id=?", ids[0]);
                case "missing-account" -> jdbc.update("UPDATE password_reset_tokens SET account_id=? WHERE id=?", UuidCreator.getTimeOrderedEpoch(NOW), ids[0]);
                case "attempts" -> jdbc.update("UPDATE password_mail_outbox SET attempts=6 WHERE id=?", ids[1]);
                case "missing-cipher" -> jdbc.update("UPDATE password_mail_outbox SET encrypted_credential=NULL WHERE id=?", ids[1]);
                case "delete-account" -> jdbc.update("DELETE FROM accounts WHERE id=?", accountId);
                default -> throw new AssertionError(scenario);
            }
        }).isInstanceOf(DataAccessException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void populatedV5UpgradesWithoutChangingAccountAndRefreshRowsAndCanRepeat() throws Exception {
        String url = "jdbc:h2:mem:recovery-upgrade-" + UUID.randomUUID();
        try (var connection = DriverManager.getConnection(url, "sa", "")) {
            var old = Flyway.configure().dataSource(url, "sa", "").locations("classpath:db/migration/common", "classpath:db/migration/h2")
                    .target("5").cleanDisabled(true).load();
            old.migrate();
            var j = new org.springframework.jdbc.core.JdbcTemplate(new org.springframework.jdbc.datasource.SingleConnectionDataSource(connection, true));
            var now = OffsetDateTime.ofInstant(NOW, ZoneOffset.UTC);
            var account = UuidCreator.getTimeOrderedEpoch(NOW); var player = UuidCreator.getTimeOrderedEpoch(NOW);
            var family = UuidCreator.getTimeOrderedEpoch(NOW);
            j.update("INSERT INTO accounts(id,email,password_hash,created_at,updated_at,password_changed_at) VALUES (?,'preserved@example.test','old-hash',?,?,?)", account, now, now, now);
            j.update("INSERT INTO players(id,account_id,nickname,created_at,updated_at) VALUES (?,?,'Preserved',?,?)", player, account, now, now);
            j.update("INSERT INTO auth_sessions(id,player_id,principal_type,created_at,expires_at) VALUES (?,?,'ACCOUNT',?,?)", family, player, now, now.plusDays(7));
            j.update("INSERT INTO refresh_tokens(id,family_id,generation,credential_hash,created_at) VALUES (?,?,0,?,?)", UuidCreator.getTimeOrderedEpoch(NOW), family, "d".repeat(64), now);
            var accounts = j.queryForList("SELECT * FROM accounts"); var refresh = j.queryForList("SELECT * FROM refresh_tokens");
            var history = j.queryForList("SELECT * FROM \"flyway_schema_history\" ORDER BY \"installed_rank\"");
            var latest = Flyway.configure().configuration(old.getConfiguration()).target("6").load();
            assertThat(latest.migrate().migrationsExecuted).isEqualTo(1);
            assertThat(j.queryForList("SELECT * FROM accounts")).isEqualTo(accounts);
            assertThat(j.queryForList("SELECT * FROM refresh_tokens")).isEqualTo(refresh);
            assertThat(j.queryForList("SELECT * FROM \"flyway_schema_history\" ORDER BY \"installed_rank\""))
                    .hasSize(history.size() + 1).containsAll(history);
            assertThat(j.queryForObject("SELECT COUNT(*) FROM password_reset_tokens", Integer.class)).isZero();
            assertThat(latest.migrate().migrationsExecuted).isZero(); latest.validate();
        }
    }
}
