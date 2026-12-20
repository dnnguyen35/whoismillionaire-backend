package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PasswordRecoveryProperties;
import com.whoisthegambleking.backend.entity.PasswordMailOutbox;
import com.whoisthegambleking.backend.entity.PasswordResetToken;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.PasswordRecoveryMapper;
import com.whoisthegambleking.backend.repository.LoginIdentityRepository;
import com.whoisthegambleking.backend.repository.PasswordRecoveryRepository;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
public class PasswordRecoveryService {
    private final LoginIdentityRepository identities;
    private final PasswordRecoveryRepository recovery;
    private final SessionManagementService sessions;
    private final CredentialValidator validator;
    private final RefreshCredentialService credentials;
    private final PasswordEncoder encoder;
    private final ResetMailCipher cipher;
    private final PasswordRecoveryProperties properties;
    private final PasswordRecoveryMapper mapper;
    private final Clock clock;

    public PasswordRecoveryService(LoginIdentityRepository identities, PasswordRecoveryRepository recovery,
            SessionManagementService sessions, CredentialValidator validator, RefreshCredentialService credentials,
            PasswordEncoder encoder, ResetMailCipher cipher, PasswordRecoveryProperties properties,
            PasswordRecoveryMapper mapper, Clock clock) {
        this.identities = identities;
        this.recovery = recovery;
        this.sessions = sessions;
        this.validator = validator;
        this.credentials = credentials;
        this.encoder = encoder;
        this.cipher = cipher;
        this.properties = properties;
        this.mapper = mapper;
        this.clock = clock;
    }

    @Transactional
    public void request(String email) {
        String normalized = validator.normalizeEmail(email);
        var discovered = identities.findPlayerIdByEmail(normalized);
        if (discovered.isEmpty()) return;
        var player = identities.lockCurrentPlayer(discovered.get()).orElse(null);
        if (player == null || player.getAccount() == null) return;
        var account = identities.lockCurrentAccount(player.getAccount().getId()).orElse(null);
        if (account == null || !account.getEmail().equals(normalized) || account.getStatus() != AccountStatus.ACTIVE) return;
        var now = clock.instant();
        invalidate(account.getId());
        String raw = credentials.generate();
        var token = new PasswordResetToken(account, credentials.hash(raw), now, now.plus(properties.lifetime()));
        recovery.save(token, new PasswordMailOutbox(token, cipher.protect(raw, token.getId()), now));
    }

    @Transactional
    public void reset(String credential, String newPassword) {
        validator.validatePassword(newPassword);
        String hash;
        try { hash = credentials.hash(credential); }
        catch (AppException exception) {
            if (exception.getErrorCode() == ErrorCode.INVALID_REFRESH_TOKEN) throw invalid();
            throw exception;
        }
        var discovered = recovery.findIdentity(hash).orElseThrow(() -> new AppException(ErrorCode.INVALID_RESET_TOKEN));
        var player = identities.lockCurrentPlayer(discovered.playerId())
                .orElseThrow(() -> new AppException(ErrorCode.INVALID_RESET_TOKEN));
        if (player.getAccount() == null || !player.getAccount().getId().equals(discovered.accountId())) throw invalid();
        var account = identities.lockCurrentAccount(discovered.accountId()).orElseThrow(this::invalid);
        // Player/account serialization precedes fresh reset-token locks and family locks.
        var ownedTokens = recovery.findUnusedIds(account.getId()).stream()
                .map(id -> recovery.lockToken(id).orElseThrow(this::invalid)).toList();
        var active = ownedTokens.stream().filter(t -> t.getId().equals(discovered.tokenId())).findFirst().orElseThrow(this::invalid);
        var now = clock.instant();
        if (!active.getAccount().getId().equals(account.getId()) || !hash.equals(active.getCredentialHash())
                || !active.isActive(now) || account.getStatus() != AccountStatus.ACTIVE
                || account.getPasswordChangedAt().isAfter(active.getCreatedAt())) throw invalid();
        account.changePassword(encoder.encode(newPassword), now);
        ownedTokens.forEach(t -> t.consume(now));
        sessions.lockAll(player.getId()).forEach(f -> f.revoke(now));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void invalidate(UUID accountId) {
        for (var id : recovery.findUnusedIds(accountId)) recovery.lockToken(id).orElseThrow(this::invalid).consume(clock.instant());
    }

    @Transactional(readOnly = true)
    public List<UUID> pendingMail() { return recovery.findDueMailIds(clock.instant()); }

    @Transactional
    public Optional<MailAttempt> claimMail(UUID id) {
        var mail = recovery.lockMail(id).orElse(null);
        var now = clock.instant();
        if (mail == null || mail.getDeliveredAt() != null || mail.getAttempts() >= 5 || now.isBefore(mail.getNextAttemptAt())
                || !mail.getResetToken().isActive(now) || mail.getResetToken().getAccount().getStatus() != AccountStatus.ACTIVE) return Optional.empty();
        mail.claim(now);
        return Optional.of(mapper.toAttempt(mail));
    }

    @Transactional
    public void mailDelivered(UUID id, int attempt) {
        recovery.lockMail(id).orElseThrow(() -> new AppException(ErrorCode.INTERNAL_ERROR)).delivered(attempt, clock.instant());
    }

    private AppException invalid() { return new AppException(ErrorCode.INVALID_RESET_TOKEN); }

    public record MailAttempt(UUID id, UUID tokenId, int attempt, String recipient, String encryptedCredential) {
        @Override public String toString() { return "MailAttempt[credentials=[REDACTED]]"; }
    }
}
