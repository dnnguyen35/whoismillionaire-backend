package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.dto.response.PlayerProfileResponse;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.PlayerMapper;
import com.whoisthegambleking.backend.repository.AccountRepository;
import com.whoisthegambleking.backend.repository.PlayerRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.UUID;

@Service
public class GuestUpgradeService {
    private final PlayerRepository players;
    private final AccountRepository accounts;
    private final CredentialValidator credentials;
    private final PasswordEncoder passwordEncoder;
    private final PlayerMapper mapper;
    private final Clock clock;

    public GuestUpgradeService(PlayerRepository players, AccountRepository accounts,
                               CredentialValidator credentials, PasswordEncoder passwordEncoder,
                               PlayerMapper mapper, Clock clock) {
        this.players = players;
        this.accounts = accounts;
        this.credentials = credentials;
        this.passwordEncoder = passwordEncoder;
        this.mapper = mapper;
        this.clock = clock;
    }

    // Internal trusted identity only, not proof of ownership. F12.6 must supply a
    // verified GUEST principal and retire guest refresh families in the same transaction.
    @Transactional
    public PlayerProfileResponse upgrade(UUID currentPlayerId, String email, String password) {
        if (currentPlayerId == null) {
            throw new AppException(ErrorCode.UNAUTHENTICATED);
        }
        String normalizedEmail = credentials.normalizeEmail(email);
        credentials.validatePassword(password);
        var player = players.findLockedById(currentPlayerId)
                .orElseThrow(() -> new AppException(ErrorCode.PLAYER_NOT_FOUND));
        if (player.getAccount() != null) {
            throw new AppException(ErrorCode.PLAYER_ALREADY_REGISTERED);
        }
        if (accounts.findByEmail(normalizedEmail).isPresent()) {
            throw new AppException(ErrorCode.REGISTRATION_CONFLICT);
        }

        String hash = passwordEncoder.encode(password);
        var now = clock.instant();
        if (now.isBefore(player.getUpdatedAt())) {
            throw new IllegalArgumentException("Account link time precedes the last player update");
        }
        var account = new Account(normalizedEmail, hash, AccountRole.PLAYER, now);
        try {
            account = accounts.saveAndFlush(account);
        } catch (DataIntegrityViolationException exception) {
            if (AccountConstraintErrors.isEmailConflict(exception)) {
                throw new AppException(ErrorCode.REGISTRATION_CONFLICT);
            }
            throw exception;
        }
        player.linkAccount(account, now);
        // Managed locked entity: dirty checking owns link/revision persistence.
        return mapper.toResponse(player);
    }
}
