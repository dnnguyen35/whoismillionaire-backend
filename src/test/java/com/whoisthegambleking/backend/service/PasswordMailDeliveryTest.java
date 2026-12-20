package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PasswordRecoveryProperties;
import com.whoisthegambleking.backend.exception.AppException;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;

class PasswordMailDeliveryTest {
    private final PasswordRecoveryProperties properties = new PasswordRecoveryProperties(null, false,
            Base64.getEncoder().encodeToString(new byte[32]), "https://example.test/reset-password", null);

    @Test void encryptedDeliveryPayloadAuthenticatesTokenIdentityAndRequiresProductionKey() {
        var cipher = new ResetMailCipher(properties, new MockEnvironment().withProperty("spring.profiles.active", "prod"), new SecureRandom());
        var id = UUID.randomUUID(); var raw = "x".repeat(43); var encrypted = cipher.protect(raw, id);
        assertThat(encrypted).doesNotContain(raw);
        assertThat(cipher.reveal(encrypted, id)).isEqualTo(raw);
        assertThatThrownBy(() -> cipher.reveal(encrypted, UUID.randomUUID())).isInstanceOf(AppException.class);
        assertThatThrownBy(() -> new ResetMailCipher(new PasswordRecoveryProperties(null, false, null, null, null),
                new MockEnvironment(), new SecureRandom())).isInstanceOf(IllegalStateException.class);
    }

    @Test void sendFailureLeavesClaimForRetryAndSuccessAcknowledgesOnlyItsAttempt() {
        var recovery = mock(PasswordRecoveryService.class); var cipher = mock(ResetMailCipher.class);
        var sender = mock(PasswordMailSender.class); var id = UUID.randomUUID(); var tokenId = UUID.randomUUID();
        var attempt = new PasswordRecoveryService.MailAttempt(id, tokenId, 1, "member@example.test", "encrypted");
        when(recovery.pendingMail()).thenReturn(List.of(id)); when(recovery.claimMail(id)).thenReturn(Optional.of(attempt));
        when(cipher.reveal("encrypted", tokenId)).thenReturn("raw-fixture");
        doThrow(new IllegalStateException("private SMTP fixture")).doNothing().when(sender).send(any(), any());
        var delivery = new PasswordMailDelivery(recovery, cipher, sender, properties);
        delivery.deliverPending();
        verify(recovery, never()).mailDelivered(any(), anyInt());
        delivery.deliverPending();
        verify(recovery).mailDelivered(id, 1);
        assertThat(attempt.toString()).doesNotContain("member@example.test", "encrypted");
    }
}
