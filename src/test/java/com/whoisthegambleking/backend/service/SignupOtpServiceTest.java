package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.dto.request.RegistrationRequest;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionSynchronization;
import java.time.Instant;
import java.util.Base64;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.doThrow;

@ExtendWith(MockitoExtension.class)
class SignupOtpServiceTest {
    @Mock private PendingSignupService pending;
    @Mock private SignupCompletionService completion;
    @Mock private ResetMailCipher cipher;
    @Mock private PasswordMailSender mail;
    private final Instant now = Instant.parse("2026-12-07T04:00:00Z");
    private final String cookie = Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]);
    private final PendingSignupService.Pending state = new PendingSignupService.Pending(
            com.github.f4b6a3.uuid.UuidCreator.getTimeOrderedEpoch(now), "member@example.test", "frozen-hash", "Member", AvatarCode.AVATAR_01,
            null, null, now, now.plusSeconds(300), now.plusSeconds(60), "encrypted-code");
    private final PendingSignupService.Session session = new PendingSignupService.Session(cookie, state);
    private final PendingSignupService.Claim claim = new PendingSignupService.Claim(cookie, state, cookie);
    private final RegistrationRequest request = new RegistrationRequest(" MEMBER@EXAMPLE.TEST ", " Replacement password fixture ", "Member", null);
    private SignupOtpService service;

    @BeforeEach void setup() { service = new SignupOtpService(pending, completion, new CredentialValidator(), new PlayerProfileValidator(), cipher, mail); }

    private void error(Runnable action, ErrorCode code) {
        assertThatThrownBy(action::run).isInstanceOf(AppException.class)
                .satisfies(e -> assertThat(((AppException)e).getErrorCode()).isEqualTo(code));
    }

    @Test void initialSignupDefersMailUntilTheControllerCanIssueItsCookie() {
        when(pending.begin(state.email(), request.password(), "Member", null, null)).thenReturn(session);
        var start = service.register(null, request);
        assertThat(start.session()).isEqualTo(session); assertThat(start.created()).isTrue();
        verifyNoInteractions(mail, cipher);
        when(cipher.reveal("encrypted-code", state.signupId())).thenReturn("000042");
        service.deliverInitial(start);
        verify(mail).sendSignupCode(state.email(), "000042", state.expiresAt());
    }

    @Test void continuationOverwritesPasswordWithoutSendingMailOrCreatingAnotherSession() {
        when(pending.resume(cookie, null)).thenReturn(state);
        when(pending.updatePassword(cookie, request.password(), null)).thenReturn(state);
        var start = service.register(cookie, request);
        assertThat(start.created()).isFalse(); assertThat(start.session().cookie()).isEqualTo(cookie);
        service.deliverInitial(start);
        verifyNoInteractions(mail, cipher);
        verify(pending, never()).begin(any(), any(), any(), any(), any());
    }

    @Test void aLiveSessionCannotSilentlySwitchEmail() {
        when(pending.resume(cookie, null)).thenReturn(state);
        var other = new RegistrationRequest("other@example.test", request.password(), "Member", null);
        error(() -> service.register(cookie, other), ErrorCode.INVALID_REQUEST);
        verify(pending, never()).updatePassword(any(), any(), any());
        verifyNoInteractions(mail, cipher);
    }

    @Test void expiredSessionAllowsFreshSignupInsteadOfPasswordContinuation() {
        when(pending.resume(cookie, null)).thenThrow(new AppException(ErrorCode.INVALID_SIGNUP_SESSION));
        when(pending.begin(state.email(), request.password(), "Member", null, null)).thenReturn(session);
        assertThat(service.register(cookie, request).created()).isTrue();
    }

    @ParameterizedTest @ValueSource(strings = {"not-started", "rollback", "unknown", "committed"})
    void releaseDependsOnConfirmedTransactionOutcomeAndNeverOverridesTheOriginalFailure(String outcome) {
        when(pending.claim(cookie, "000042", null)).thenReturn(claim);
        when(completion.complete(eq(claim), isNull(), any())).thenAnswer(call -> {
            var observed = (SignupCompletionService.Outcome) call.getArgument(2);
            if (!outcome.equals("not-started")) {
                ReflectionTestUtils.setField(observed, "entered", true);
                ReflectionTestUtils.setField(observed, "status", switch (outcome) {
                    case "rollback" -> TransactionSynchronization.STATUS_ROLLED_BACK;
                    case "committed" -> TransactionSynchronization.STATUS_COMMITTED;
                    default -> TransactionSynchronization.STATUS_UNKNOWN;
                });
            }
            throw new QueryTimeoutException("private DB failure");
        });
        error(() -> service.verify(cookie, "000042", null), ErrorCode.INTERNAL_ERROR);
        if (outcome.equals("not-started") || outcome.equals("rollback")) verify(pending).release(claim, null);
        else verify(pending, never()).release(any(), any());
        verify(pending, never()).finish(any(), any());
        assertThat(claim.pending().passwordHash()).isEqualTo("frozen-hash");
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void claimedRetryConsultsReceiptWithoutCompletingAgainOrUnlockingInFlightWork(boolean committed) {
        when(pending.claim(cookie, "000042", null)).thenThrow(new AppException(ErrorCode.SIGNUP_IN_PROGRESS));
        when(pending.recover(cookie, "000042", null)).thenReturn(claim);
        when(completion.isCompleted(claim, null)).thenReturn(committed);
        error(() -> service.verify(cookie, "000042", null), committed ? ErrorCode.SIGNUP_ALREADY_COMPLETED : ErrorCode.SIGNUP_IN_PROGRESS);
        verify(completion, never()).complete(any(), any(), any());
        verify(pending, never()).release(any(), any());
        if (committed) verify(pending).finish(claim, null);
        else verify(pending, never()).finish(any(), any());
    }
}
