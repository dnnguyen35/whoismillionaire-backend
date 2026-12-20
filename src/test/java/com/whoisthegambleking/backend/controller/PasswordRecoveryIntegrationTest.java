package com.whoisthegambleking.backend.controller;

import com.whoisthegambleking.backend.service.PasswordMailDelivery;
import com.whoisthegambleking.backend.service.PasswordMailSender;
import com.whoisthegambleking.backend.service.ResetMailCipher;
import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.util.List;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.ArgumentMatchers.anyString;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class PasswordRecoveryIntegrationTest extends AuthenticationHttpSupport {
    @Autowired private ResetMailCipher cipher;
    @Autowired private PasswordMailDelivery delivery;
    @Autowired private PasswordMailSender sender;
    private static final String NEW = " New recovered password 123 ";

    private String requestReset() throws Exception {
        mvc.perform(authPost("/api/auth/password/forgot", "{\"email\":\"member@example.test\"}"))
                .andExpect(status().isAccepted());
        var row = jdbc.queryForMap("SELECT t.id, m.encrypted_credential FROM password_reset_tokens t JOIN password_mail_outbox m ON m.reset_token_id=t.id WHERE t.consumed_at IS NULL");
        return cipher.reveal((String)row.get("ENCRYPTED_CREDENTIAL"), (UUID)row.get("ID"));
    }

    @Test void knownUnknownAndLockedEmailsHaveSamePublicResponseAndNoPlaintextStorage() throws Exception {
        register(); var raw = requestReset(); var before = snapshot();
        assertThat(json.writeValueAsString(before)).doesNotContain(raw);
        var unknown = mvc.perform(authPost("/api/auth/password/forgot", "{\"email\":\"missing@example.test\"}"))
                .andExpect(status().isAccepted()).andReturn();
        assertThat(body(unknown).get("data").isNull()).isTrue();
        assertThat(body(unknown).get("error").isNull()).isTrue();
        assertThat(snapshot()).isEqualTo(before);
        jdbc.update("UPDATE accounts SET status='LOCKED'"); before = snapshot();
        mvc.perform(authPost("/api/auth/password/forgot", "{\"email\":\"member@example.test\"}"))
                .andExpect(status().isAccepted());
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"forgot", "reset"})
    void recoveryQuotaPrecedesCsrfAndParsing(String endpoint) throws Exception {
        when(redis.execute(any(org.springframework.data.redis.core.script.RedisScript.class), anyList(), any(Object[].class)))
                .thenReturn(List.of(0L, 0L, 60000L));
        var before = snapshot();
        mvc.perform(post("/api/auth/password/" + endpoint).content("bad-json"))
                .andExpect(status().isTooManyRequests());
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void resetChangesPasswordConsumesTokenRevokesRefreshAndCannotReplay() throws Exception {
        var account = register(); var raw = requestReset();
        var input = json.writeValueAsString(Map.of("token", raw, "newPassword", NEW));
        var result = mvc.perform(authPost("/api/auth/password/reset", input)).andExpect(status().isOk()).andReturn();
        assertThat(result.getResponse().getContentAsString()).doesNotContain(raw);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM auth_sessions WHERE revoked_at IS NULL", Integer.class)).isZero();
        var after = snapshot();
        mvc.perform(authPost("/api/auth/password/reset", input)).andExpect(status().isBadRequest());
        assertThat(snapshot()).isEqualTo(after);
        mvc.perform(authPost("/api/auth/refresh", "").cookie(account.getResponse().getCookie(cookies.refreshName())))
                .andExpect(status().isUnauthorized());
        mvc.perform(authPost("/api/auth/login", json.writeValueAsString(Map.of("email", "member@example.test", "password", NEW))))
                .andExpect(status().isOk());
    }

    @Test void expiredCredentialIsRejectedAtExactDeadlineWithoutWrites() throws Exception {
        register(); var raw = requestReset();
        jdbc.update("UPDATE password_reset_tokens SET created_at=DATEADD('SECOND',-60,created_at), expires_at=created_at");
        // SQL right-hand values use the original creation time, equal to the fixed Clock.
        var before = snapshot();
        mvc.perform(authPost("/api/auth/password/reset", json.writeValueAsString(Map.of("token", raw, "newPassword", NEW))))
                .andExpect(status().isBadRequest());
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void passwordChangeInvalidatesPendingResetEvenAtTheSameClockInstant() throws Exception {
        var account = register(); var raw = requestReset();
        mvc.perform(authPost("/api/auth/password/change", json.writeValueAsString(Map.of("currentPassword", PASSWORD, "newPassword", NEW)))
                .header(HttpHeaders.AUTHORIZATION, bearer(account))).andExpect(status().isOk());
        var before = snapshot();
        mvc.perform(authPost("/api/auth/password/reset", json.writeValueAsString(Map.of("token", raw, "newPassword", PASSWORD))))
                .andExpect(status().isBadRequest());
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void commitFailureRollsBackConsumptionPasswordAndSessionRevocationWithoutCookies() throws Exception {
        register(); var raw = requestReset(); var before = snapshot();
        jdbc.execute("ALTER TABLE auth_sessions ADD CONSTRAINT ck_reset_rollback CHECK (revoked_at IS NULL)");
        try {
            var result = mvc.perform(authPost("/api/auth/password/reset", json.writeValueAsString(Map.of("token", raw, "newPassword", NEW))))
                    .andExpect(status().isConflict()).andReturn();
            assertThat(result.getResponse().getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
            assertThat(snapshot()).isEqualTo(before);
        } finally { jdbc.execute("ALTER TABLE auth_sessions DROP CONSTRAINT ck_reset_rollback"); }
    }

    @Test void mailSendsAfterClaimCommitAndRetriesOnlyAfterLeaseThenScrubsCiphertext() throws Exception {
        register(); var raw = requestReset(); var sends = new AtomicInteger();
        doAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            assertThat(jdbc.queryForObject("SELECT attempts FROM password_mail_outbox", Integer.class)).isEqualTo(sends.get() + 1);
            assertThat((String)call.getArgument(1)).endsWith("?token=" + raw);
            if (sends.incrementAndGet() == 1) throw new IllegalStateException("private SMTP fixture");
            return null;
        }).when(sender).send(anyString(), anyString());
        delivery.deliverPending(); delivery.deliverPending();
        assertThat(sends.get()).isEqualTo(1);
        jdbc.update("UPDATE password_mail_outbox SET next_attempt_at=created_at");
        delivery.deliverPending();
        assertThat(sends.get()).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT delivered_at IS NOT NULL AND encrypted_credential IS NULL FROM password_mail_outbox", Boolean.class)).isTrue();
    }
}
