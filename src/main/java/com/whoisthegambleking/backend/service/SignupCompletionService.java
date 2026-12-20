package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.AuthProperties;
import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.response.PlayerProfileResponse;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.PlayerMapper;
import com.whoisthegambleking.backend.repository.AccountRepository;
import com.whoisthegambleking.backend.repository.AuthSessionRepository;
import com.whoisthegambleking.backend.repository.LoginIdentityRepository;
import com.whoisthegambleking.backend.repository.PlayerRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

@Service
public class SignupCompletionService {
    private final AccountRepository accounts;
    private final PlayerRepository players;
    private final LoginIdentityRepository identities;
    private final RefreshTokenRepository tokens;
    private final AuthSessionRepository families;
    private final RefreshTokenIssuanceService refresh;
    private final AccessTokenService access;
    private final PlayerMapper mapper;
    private final RefreshCredentialService secrets;
    private final AuthProperties auth;
    private final Clock clock;

    public SignupCompletionService(AccountRepository accounts, PlayerRepository players, LoginIdentityRepository identities,
            RefreshTokenRepository tokens, AuthSessionRepository families, RefreshTokenIssuanceService refresh,
            AccessTokenService access, PlayerMapper mapper, RefreshCredentialService secrets, AuthProperties auth, Clock clock) {
        this.accounts = accounts;
        this.players = players;
        this.identities = identities;
        this.tokens = tokens;
        this.families = families;
        this.refresh = refresh;
        this.access = access;
        this.mapper = mapper;
        this.secrets = secrets;
        this.auth = auth;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public void requireAvailableEmail(String email) {
        if (accounts.findByEmail(email).isPresent()) throw new AppException(ErrorCode.REGISTRATION_CONFLICT);
    }

    @Transactional
    public PlayerProfileResponse guestProfile(PlayerPrincipal principal) { return mapper.toResponse(lockGuest(principal).player()); }

    @Transactional(readOnly = true)
    public boolean isCompleted(PendingSignupService.Claim claim, PlayerPrincipal principal) {
        var data = claim.pending();
        requireBinding(data, principal);
        var receipt = accounts.findBySignupId(data.signupId());
        if (receipt.isEmpty()) return false;
        var account = receipt.get();
        if (!account.getEmail().equals(data.email()) || account.getSignupOwnerHash() == null
                || !MessageDigest.isEqual(account.getSignupOwnerHash().getBytes(StandardCharsets.US_ASCII),
                    secrets.hash(claim.cookie()).getBytes(StandardCharsets.US_ASCII))) throw new AppException(ErrorCode.FORBIDDEN);
        if (data.guestPlayerId() != null && players.findByAccountId(account.getId())
                .filter(p -> p.getId().equals(data.guestPlayerId())).isEmpty()) throw new AppException(ErrorCode.FORBIDDEN);
        return true;
    }

    // Only the coordinator passes a claim obtained from the OTP store. The transaction
    // owns DB completion; Redis is deliberately outside this boundary.
    @Transactional
    public RegisteredAccount complete(PendingSignupService.Claim claim,
            PlayerPrincipal principal, Outcome outcome) {
        outcome.entered = true;
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCompletion(int status) { outcome.status = status; }
        });
        var data = claim.pending();
        requireBinding(data, principal);
        if (!clock.instant().isBefore(data.expiresAt())) throw new AppException(ErrorCode.INVALID_SIGNUP_SESSION);
        if (accounts.findBySignupId(data.signupId()).isPresent()) throw new AppException(ErrorCode.SIGNUP_ALREADY_COMPLETED);
        GuestState guest = principal == null ? null : lockGuest(principal);
        requireAvailableEmail(data.email());
        var now = clock.instant();
        var account = new Account(data.email(), data.passwordHash(), AccountRole.PLAYER, now);
        account.recordVerifiedSignup(data.signupId(), secrets.hash(claim.cookie()), now);
        try { account = accounts.saveAndFlush(account); }
        catch (DataIntegrityViolationException exception) {
            if (AccountConstraintErrors.isEmailConflict(exception)) throw new AppException(ErrorCode.REGISTRATION_CONFLICT);
            throw exception;
        }
        Player player;
        if (guest == null) {
            player = new Player(data.nickname(), data.avatarCode(), now);
            player.linkAccount(account, now);
            player = players.saveAndFlush(player);
        } else {
            player = guest.player();
            player.linkAccount(account, now);
            guest.families().forEach(f -> f.revoke(now));
            players.flush();
        }
        var profile = mapper.toResponse(player);
        var issuedAt = clock.instant();
        var family = families.saveAndFlush(new AuthSession(player, PrincipalType.ACCOUNT, issuedAt, issuedAt.plus(auth.familyLifetime())));
        var credential = refresh.issueInitial(player.getId(), family.getId());
        return new RegisteredAccount(profile, family.getId(), family.getExpiresAt(),
                access.issue(player, family), credential);
    }

    private void requireBinding(PendingSignupService.Pending pending, PlayerPrincipal principal) {
        if (principal == null) {
            if (pending.guestPlayerId() != null || pending.guestSessionId() != null) throw new AppException(ErrorCode.FORBIDDEN);
        } else if (!Objects.equals(pending.guestPlayerId(), principal.playerId())
                || !Objects.equals(pending.guestSessionId(), principal.authSessionId())
                || principal.principalType() != PrincipalType.GUEST || principal.accountId() != null) {
            throw new AppException(ErrorCode.FORBIDDEN);
        }
    }

    private GuestState lockGuest(PlayerPrincipal principal) {
        if (principal == null || principal.playerId() == null || principal.authSessionId() == null) throw new AppException(ErrorCode.UNAUTHENTICATED);
        if (principal.principalType() != PrincipalType.GUEST || principal.accountId() != null || principal.role() != AccountRole.PLAYER) {
            throw new AppException(ErrorCode.FORBIDDEN);
        }
        var player = identities.lockCurrentPlayer(principal.playerId()).orElseThrow(() -> new AppException(ErrorCode.UNAUTHENTICATED));
        if (player.getAccount() != null) throw new AppException(ErrorCode.FORBIDDEN);
        var owned = new ArrayList<AuthSession>();
        AuthSession current = null;
        var now = clock.instant();
        for (var id : tokens.findGuestFamilyIds(player.getId())) {
            var family = tokens.lockCurrentFamily(id, player.getId()).orElseThrow(() -> new AppException(ErrorCode.UNAUTHENTICATED));
            if (family.getPrincipalType() != PrincipalType.GUEST || now.isBefore(family.getCreatedAt())) throw new AppException(ErrorCode.UNAUTHENTICATED);
            owned.add(family);
            if (id.equals(principal.authSessionId())) current = family;
        }
        if (current == null || !current.isActive(now)) throw new AppException(ErrorCode.UNAUTHENTICATED);
        return new GuestState(player, owned);
    }

    public record RegisteredAccount(PlayerProfileResponse player, UUID authSessionId, Instant sessionExpiresAt,
                                     AccessTokenService.AccessToken accessToken,
                                     RefreshTokenIssuanceService.IssuedRefreshToken refresh) {
        @Override
        public String toString() { return "RegisteredAccount[credentials=[REDACTED]]"; }
    }

    private record GuestState(Player player, List<AuthSession> families) {}
    public static final class Outcome {
        private volatile boolean entered;
        private volatile int status = TransactionSynchronization.STATUS_UNKNOWN;
        public boolean rolledBack() { return !entered || status == TransactionSynchronization.STATUS_ROLLED_BACK; }
    }
}
