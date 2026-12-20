package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.dto.response.PlayerProfileResponse;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AvatarCode;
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

@Service
public class AccountRegistrationService {
    private final AccountRepository accounts;
    private final PlayerRepository players;
    private final CredentialValidator credentials;
    private final PlayerProfileValidator profiles;
    private final PasswordEncoder passwordEncoder;
    private final PlayerMapper mapper;
    private final Clock clock;

    public AccountRegistrationService(AccountRepository accounts, PlayerRepository players,
                                      CredentialValidator credentials, PlayerProfileValidator profiles,
                                      PasswordEncoder passwordEncoder, PlayerMapper mapper, Clock clock) {
        this.accounts = accounts;
        this.players = players;
        this.credentials = credentials;
        this.profiles = profiles;
        this.passwordEncoder = passwordEncoder;
        this.mapper = mapper;
        this.clock = clock;
    }

    // Internal only. Future auth orchestration must join this transaction and own
    // session/refresh/JWT creation; no credentials are issued by this operation.
    @Transactional
    public PlayerProfileResponse register(String email, String password, String nickname, AvatarCode avatarCode) {
        String normalizedEmail = credentials.normalizeEmail(email);
        credentials.validatePassword(password);
        String normalizedNickname = profiles.normalizeNickname(nickname);
        var avatar = avatarCode == null ? AvatarCode.AVATAR_01 : avatarCode;
        if (accounts.findByEmail(normalizedEmail).isPresent()) {
            throw new AppException(ErrorCode.REGISTRATION_CONFLICT);
        }

        String hash = passwordEncoder.encode(password);
        var now = clock.instant();
        var account = new Account(normalizedEmail, hash, AccountRole.PLAYER, now);
        var player = new Player(normalizedNickname, avatar, now);
        try {
            // V3's email UNIQUE is immediate. Flush here so a racing insertion
            // fails inside this method; rethrow to roll back, never continue.
            account = accounts.saveAndFlush(account);
        } catch (DataIntegrityViolationException exception) {
            if (AccountConstraintErrors.isEmailConflict(exception)) {
                throw new AppException(ErrorCode.REGISTRATION_CONFLICT);
            }
            throw exception;
        }
        player.linkAccount(account, now);
        return mapper.toResponse(players.save(player));
    }

}
