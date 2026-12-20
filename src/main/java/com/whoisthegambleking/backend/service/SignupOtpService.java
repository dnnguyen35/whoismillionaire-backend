package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.request.GuestUpgradeRequest;
import com.whoisthegambleking.backend.dto.request.RegistrationRequest;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(propagation = Propagation.NEVER)
public class SignupOtpService {
    private static final Logger log = LoggerFactory.getLogger(SignupOtpService.class);
    private final PendingSignupService pending;
    private final SignupCompletionService completion;
    private final CredentialValidator credentials;
    private final PlayerProfileValidator profiles;
    private final ResetMailCipher cipher;
    private final PasswordMailSender mail;

    public SignupOtpService(PendingSignupService pending, SignupCompletionService completion, CredentialValidator credentials,
                            PlayerProfileValidator profiles, ResetMailCipher cipher, PasswordMailSender mail) {
        this.pending = pending;
        this.completion = completion;
        this.credentials = credentials;
        this.profiles = profiles;
        this.cipher = cipher;
        this.mail = mail;
    }

    public Start register(String cookie, RegistrationRequest request) {
        String email = credentials.normalizeEmail(request.email());
        profiles.normalizeNickname(request.nickname());
        completion.requireAvailableEmail(email);
        var resumed = continuePassword(cookie, email, request.password(), null);
        if (resumed != null) return resumed;
        return new Start(pending.begin(email, request.password(), request.nickname(), request.avatarCode(), null), true);
    }

    public Start upgrade(String cookie, PlayerPrincipal principal, GuestUpgradeRequest request) {
        var profile = completion.guestProfile(principal);
        String email = credentials.normalizeEmail(request.email());
        completion.requireAvailableEmail(email);
        var resumed = continuePassword(cookie, email, request.password(), principal);
        if (resumed != null) return resumed;
        return new Start(pending.begin(email, request.password(), profile.nickname(), profile.avatarCode(), principal), true);
    }

    private Start continuePassword(String cookie, String email, String password, PlayerPrincipal principal) {
        if (cookie == null) return null;
        PendingSignupService.Pending current;
        try { current = pending.resume(cookie, principal); }
        catch (AppException exception) {
            if (exception.getErrorCode() == ErrorCode.INVALID_SIGNUP_SESSION) return null;
            throw exception;
        }
        if (!current.email().equals(email)) throw new AppException(ErrorCode.INVALID_REQUEST);
        return new Start(new PendingSignupService.Session(cookie, pending.updatePassword(cookie, password, principal)), false);
    }

    public PendingSignupService.Pending resume(String cookie, PlayerPrincipal principal) {
        if (principal != null) completion.guestProfile(principal);
        return pending.resume(cookie, principal);
    }

    public void deliverInitial(Start start) {
        if (start.created()) send(start.session().pending());
    }

    public PendingSignupService.Pending resend(String cookie, PlayerPrincipal principal) {
        if (principal != null) completion.guestProfile(principal);
        var state = pending.resend(cookie, principal);
        send(state);
        return state;
    }

    private void send(PendingSignupService.Pending state) {
        try { mail.sendSignupCode(state.email(), cipher.reveal(state.encryptedOtp(), state.signupId()), state.expiresAt()); }
        catch (RuntimeException exception) { throw new AppException(ErrorCode.SIGNUP_UNAVAILABLE); }
    }

    public SignupCompletionService.RegisteredAccount verify(String cookie, String otp, PlayerPrincipal principal) {
        PendingSignupService.Claim claim;
        try { claim = pending.claim(cookie, otp, principal); }
        catch (AppException exception) {
            if (exception.getErrorCode() != ErrorCode.SIGNUP_IN_PROGRESS) throw exception;
            claim = pending.recover(cookie, otp, principal);
            if (!completion.isCompleted(claim, principal)) throw exception;
            finishQuietly(claim, principal);
            throw new AppException(ErrorCode.SIGNUP_ALREADY_COMPLETED);
        }
        var outcome = new SignupCompletionService.Outcome();
        SignupCompletionService.RegisteredAccount result;
        try { result = completion.complete(claim, principal, outcome); }
        catch (RuntimeException exception) {
            if (outcome.rolledBack()) {
                try { pending.release(claim, principal); }
                catch (RuntimeException cleanup) { log.warn("Signup rollback cleanup deferred"); }
            }
            if (exception instanceof DataAccessException) throw new AppException(ErrorCode.INTERNAL_ERROR);
            throw exception;
        }
        finishQuietly(claim, principal);
        return result;
    }

    private void finishQuietly(PendingSignupService.Claim claim, PlayerPrincipal principal) {
        try { pending.finish(claim, principal); }
        catch (RuntimeException exception) { log.warn("Committed signup cleanup deferred"); }
    }

    public record Start(PendingSignupService.Session session, boolean created) {
        @Override public String toString() { return "SignupStart[credentials=[REDACTED]]"; }
    }
}
