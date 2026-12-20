package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AdminAuditLog;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.repository.AccountRepository;
import com.whoisthegambleking.backend.repository.AdminAuditLogRepository;
import com.whoisthegambleking.backend.repository.PlayerRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Clock;
import java.util.UUID;

@Service
public class AdminBootstrapService {
    private final AccountRepository accounts;
    private final PlayerRepository players;
    private final AdminAuditLogRepository audits;
    private final CredentialValidator credentials;
    private final PlayerProfileValidator profiles;
    private final PasswordEncoder encoder;
    private final Clock clock;

    public AdminBootstrapService(AccountRepository accounts, PlayerRepository players, AdminAuditLogRepository audits,
            CredentialValidator credentials, PlayerProfileValidator profiles, PasswordEncoder encoder, Clock clock) {
        this.accounts = accounts;
        this.players = players;
        this.audits = audits;
        this.credentials = credentials;
        this.profiles = profiles;
        this.encoder = encoder;
        this.clock = clock;
    }

    @Transactional
    public UUID bootstrap(String email, String password, String nickname) {
        String normalized = credentials.normalizeEmail(email);
        credentials.validatePassword(password);
        String profile = profiles.normalizeNickname(nickname);
        var existing = accounts.findByEmail(normalized);
        if (existing.isPresent()) {
            if (existing.get().getRole() != AccountRole.ADMIN || players.findByAccountId(existing.get().getId()).isEmpty()) {
                throw new AppException(ErrorCode.REGISTRATION_CONFLICT);
            }
            return existing.get().getId();
        }
        var now = clock.instant();
        var account = new Account(normalized, encoder.encode(password), AccountRole.ADMIN, now);
        try { account = accounts.saveAndFlush(account); }
        catch (DataIntegrityViolationException exception) {
            if (AccountConstraintErrors.isEmailConflict(exception)) throw new AppException(ErrorCode.REGISTRATION_CONFLICT);
            throw exception;
        }
        var player = new Player(profile, AvatarCode.AVATAR_01, now);
        player.linkAccount(account, now); players.save(player);
        audits.save(new AdminAuditLog(player.getId().toString(), "ADMIN_BOOTSTRAPPED", account.getId().toString(),
                "Administrator created by explicit bootstrap", now));
        return account.getId();
    }
}
