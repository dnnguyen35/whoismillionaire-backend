package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Clock;

@Service
public class PasswordChangeService {
    private final CurrentIdentityService identities;
    private final SessionManagementService sessions;
    private final CredentialValidator validator;
    private final PasswordEncoder encoder;
    private final Clock clock;
    private final PasswordRecoveryService recovery;

    public PasswordChangeService(CurrentIdentityService identities, SessionManagementService sessions,
                                 CredentialValidator validator, PasswordEncoder encoder, Clock clock, PasswordRecoveryService recovery) {
        this.identities = identities;
        this.sessions = sessions;
        this.validator = validator;
        this.encoder = encoder;
        this.clock = clock;
        this.recovery = recovery;
    }

    @Transactional
    public void change(PlayerPrincipal principal, String currentPassword, String newPassword) {
        validator.validatePassword(newPassword);
        var player = identities.lockActiveAccount(principal);
        var families = sessions.lockAll(player.getId());
        var now = clock.instant();
        if (families.stream().noneMatch(f -> f.getId().equals(principal.authSessionId())
                && f.getPrincipalType() == principal.principalType() && f.isActive(now))) {
            throw new AppException(ErrorCode.UNAUTHENTICATED);
        }
        boolean matches = false;
        if (currentPassword != null && !currentPassword.isEmpty() && currentPassword.length() <= 256) {
            try { matches = encoder.matches(currentPassword, player.getAccount().getPasswordHash()); }
            catch (IllegalArgumentException exception) { throw new AppException(ErrorCode.INVALID_CURRENT_PASSWORD); }
        }
        if (!matches) throw new AppException(ErrorCode.INVALID_CURRENT_PASSWORD);
        String hash = encoder.encode(newPassword);
        player.getAccount().changePassword(hash, now);
        recovery.invalidate(player.getAccount().getId());
        families.forEach(f -> f.revoke(now));
    }
}
