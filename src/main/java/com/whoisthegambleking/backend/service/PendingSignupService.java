package com.whoisthegambleking.backend.service;

import com.github.f4b6a3.uuid.UuidCreator;
import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.configuration.RateLimitProperties;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.exception.RateLimitExceededException;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.data.redis.serializer.SerializationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

@Service
public class PendingSignupService {
    private static final Duration LIFETIME = Duration.ofMinutes(5);
    private final StringRedisTemplate redis;
    private final RedisScript<List> script;
    private final String namespace;
    private final CredentialValidator credentials;
    private final PlayerProfileValidator profiles;
    private final PasswordEncoder encoder;
    private final RefreshCredentialService secrets;
    private final ResetMailCipher cipher;
    private final ObjectMapper json;
    private final SecureRandom random;
    private final Clock clock;
    private final SecretKey otpKey;

    public PendingSignupService(StringRedisTemplate redis, @Qualifier("pendingSignupScript") RedisScript<List> script,
            RateLimitProperties properties, CredentialValidator credentials, PlayerProfileValidator profiles,
            PasswordEncoder encoder, RefreshCredentialService secrets, ResetMailCipher cipher, ObjectMapper json,
            SecureRandom random, Clock clock, SecretKey jwtSecretKey) {
        this.redis = redis;
        this.script = script;
        this.namespace = properties.namespace() + ":signup:";
        this.credentials = credentials;
        this.profiles = profiles;
        this.encoder = encoder;
        this.secrets = secrets;
        this.cipher = cipher;
        this.json = json;
        this.random = random;
        this.clock = clock;
        this.otpKey = new SecretKeySpec(mac(jwtSecretKey, "gambleking/signup-otp/key/v1"), "HmacSHA256");
    }

    // Internal only. HTTP admission and fresh DB guest eligibility checks precede calls in F12.8c.
    public Session begin(String email, String password, String nickname, AvatarCode avatar, PlayerPrincipal guest) {
        String binding = binding(guest);
        String normalizedEmail = credentials.normalizeEmail(email);
        String normalizedNickname = profiles.normalizeNickname(nickname);
        String hash = passwordHash(password);
        String cookie = secrets.generate();
        String owner = owner(cookie);
        Instant now = clock.instant();
        UUID id = UuidCreator.getTimeOrderedEpoch(now);
        String otp = String.format(Locale.ROOT, "%06d", random.nextInt(1_000_000));
        var pending = new Pending(id, normalizedEmail, hash, normalizedNickname,
                avatar == null ? AvatarCode.AVATAR_01 : avatar,
                guest == null ? null : guest.playerId(), guest == null ? null : guest.authSessionId(),
                now, now.plus(LIFETIME), now.plusSeconds(60), cipher.protect(otp, id));
        var result = run(cookie, normalizedEmail, binding, "CREATE", json.writeValueAsString(pending),
                proof(owner, otp), Long.toString(pending.expiresAt().toEpochMilli()));
        return new Session(cookie, result.pending());
    }

    public Pending resume(String cookie, PlayerPrincipal guest) {
        return run(cookie, null, binding(guest), "READ").pending();
    }

    public Pending updatePassword(String cookie, String password, PlayerPrincipal guest) {
        String binding = binding(guest);
        run(cookie, null, binding, "READ"); // Authorize ownership/state before expensive password work.
        String hash = passwordHash(password);
        return run(cookie, null, binding, "UPDATE", hash).pending();
    }

    public Pending resend(String cookie, PlayerPrincipal guest) {
        var pending = resume(cookie, guest);
        Instant next = clock.instant().plusSeconds(60);
        if (next.isAfter(pending.expiresAt())) next = pending.expiresAt();
        return run(cookie, null, binding(guest), "RESEND", next.toString()).pending();
    }

    public Claim claim(String cookie, String otp, PlayerPrincipal guest) {
        return claim(cookie, otp, guest, false);
    }

    public Claim recover(String cookie, String otp, PlayerPrincipal guest) {
        return claim(cookie, otp, guest, true);
    }

    private Claim claim(String cookie, String otp, PlayerPrincipal guest, boolean recover) {
        String binding = binding(guest);
        String owner = owner(cookie);
        if (otp == null || !otp.matches("[0-9]{6}")) throw new AppException(ErrorCode.INVALID_SIGNUP_OTP);
        String token = secrets.generate();
        var result = run(cookie, null, binding, recover ? "RECOVER" : "CLAIM", proof(owner, otp), token);
        if (!recover && !token.equals(result.claimToken())) throw unavailable();
        try { secrets.hash(result.claimToken()); }
        catch (AppException exception) { throw unavailable(); }
        return new Claim(cookie, result.pending(), result.claimToken());
    }

    // The caller must confirm DB ROLLBACK before release, or COMMIT before finish.
    // No Redis retry on ambiguous failures and no automatic lease-based unfreeze.
    public void release(Claim claim, PlayerPrincipal guest) { finishClaim(claim, guest, "RELEASE"); }
    public void finish(Claim claim, PlayerPrincipal guest) { finishClaim(claim, guest, "FINISH"); }

    private void finishClaim(Claim claim, PlayerPrincipal guest, String operation) {
        if (claim == null || claim.pending() == null || claim.token() == null) throw new AppException(ErrorCode.INVALID_REQUEST);
        run(claim.cookie(), claim.pending().email(), binding(guest), operation, claim.token());
    }

    private Result run(String cookie, String email, String binding, String operation, String... extra) {
        String key = namespace + "pending:" + owner(cookie);
        String emailKey = email == null ? key : namespace + "email:" + emailDigest(email);
        var arguments = new ArrayList<String>();
        arguments.add(operation);
        arguments.add(Long.toString(clock.instant().toEpochMilli()));
        arguments.add(binding);
        arguments.addAll(List.of(extra));
        Object reply;
        try { reply = redis.execute(script, List.of(key, emailKey), arguments.toArray()); }
        catch (DataAccessException | SerializationException exception) { throw unavailable(); }
        if (!(reply instanceof List<?> values) || values.isEmpty() || !(values.getFirst() instanceof String status)) throw unavailable();
        switch (status) {
            case "FORBIDDEN" -> throw new AppException(ErrorCode.FORBIDDEN);
            case "INVALID" -> throw new AppException(ErrorCode.INVALID_SIGNUP_SESSION);
            case "OTP_INVALID" -> throw new AppException(ErrorCode.INVALID_SIGNUP_OTP);
            case "BUSY" -> throw new AppException(ErrorCode.SIGNUP_IN_PROGRESS);
            case "EXISTS" -> throw new AppException(ErrorCode.SIGNUP_PENDING);
            case "COOLDOWN" -> {
                try {
                    long millis = Long.parseLong((String) values.get(1));
                    if (millis < 1 || millis > 60000) throw unavailable();
                    throw new RateLimitExceededException((millis + 999) / 1000);
                } catch (IndexOutOfBoundsException | ClassCastException | NumberFormatException exception) { throw unavailable(); }
            }
            case "DONE" -> {
                if (!(operation.equals("RELEASE") || operation.equals("FINISH")) || values.size() != 1) throw unavailable();
                return new Result(null, "");
            }
            case "OK" -> {
                if (operation.equals("RELEASE") || operation.equals("FINISH")) throw unavailable();
                try {
                    if (values.size() != 3 || !(values.get(1) instanceof String payload)
                            || payload.length() > 8192 || !(values.get(2) instanceof String claim)) throw unavailable();
                    var pending = json.readValue(payload, Pending.class);
                    validateStored(pending, binding);
                    return new Result(pending, claim);
                } catch (RuntimeException exception) { throw unavailable(); }
            }
            default -> throw unavailable();
        }
    }

    private void validateStored(Pending pending, String binding) {
        Instant now = clock.instant();
        if (pending == null || pending.signupId() == null || pending.signupId().version() != 7
                || pending.email() == null || !pending.email().equals(credentials.normalizeEmail(pending.email()))
                || pending.passwordHash() == null || pending.passwordHash().isBlank() || pending.passwordHash().length() > 255
                || pending.nickname() == null || !pending.nickname().equals(profiles.normalizeNickname(pending.nickname()))
                || pending.avatarCode() == null || pending.createdAt() == null || pending.expiresAt() == null || pending.resendAt() == null
                || pending.createdAt().isAfter(now) || !now.isBefore(pending.expiresAt())
                || !pending.expiresAt().equals(pending.createdAt().plus(LIFETIME))
                || pending.resendAt().isBefore(pending.createdAt()) || pending.resendAt().isAfter(pending.expiresAt())
                || pending.encryptedOtp() == null || pending.encryptedOtp().isBlank() || pending.encryptedOtp().length() > 256) throw unavailable();
        String expected = pending.guestPlayerId() == null && pending.guestSessionId() == null ? "REGISTER"
                : "UPGRADE:" + pending.guestPlayerId() + ":" + pending.guestSessionId();
        if (!expected.equals(binding)) throw unavailable();
    }

    private String binding(PlayerPrincipal guest) {
        if (guest == null) return "REGISTER";
        if (guest.principalType() != PrincipalType.GUEST || guest.role() != AccountRole.PLAYER || guest.accountId() != null
                || guest.playerId() == null || guest.authSessionId() == null) throw new AppException(ErrorCode.FORBIDDEN);
        return "UPGRADE:" + guest.playerId() + ":" + guest.authSessionId();
    }

    private String passwordHash(String password) {
        credentials.validatePassword(password);
        String hash = encoder.encode(password);
        if (hash == null || hash.isBlank() || hash.length() > 255) throw new AppException(ErrorCode.INTERNAL_ERROR);
        return hash;
    }

    private String owner(String cookie) {
        try { return secrets.hash(cookie); }
        catch (AppException exception) {
            if (exception.getErrorCode() == ErrorCode.INVALID_REFRESH_TOKEN) throw new AppException(ErrorCode.INVALID_SIGNUP_SESSION);
            throw exception;
        }
    }

    private String proof(String owner, String otp) {
        return HexFormat.of().formatHex(mac(otpKey, "gambleking/signup-otp/proof/v1\u0000" + owner + "\u0000" + otp));
    }

    private byte[] mac(SecretKey key, String value) {
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            return mac.doFinal(value.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException exception) { throw new AppException(ErrorCode.INTERNAL_ERROR); }
    }

    private String emailDigest(String email) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(email.getBytes(StandardCharsets.UTF_8))); }
        catch (GeneralSecurityException exception) { throw new AppException(ErrorCode.INTERNAL_ERROR); }
    }

    private AppException unavailable() { return new AppException(ErrorCode.SIGNUP_UNAVAILABLE); }
    private record Result(Pending pending, String claimToken) {
        @Override public String toString() { return "SignupScriptResult[credentials=[REDACTED]]"; }
    }

    public record Session(String cookie, Pending pending) {
        @Override public String toString() { return "PendingSignupSession[credentials=[REDACTED]]"; }
    }
    public record Claim(String cookie, Pending pending, String token) {
        @Override public String toString() { return "PendingSignupClaim[credentials=[REDACTED]]"; }
    }
    public record Pending(UUID signupId, String email, String passwordHash, String nickname, AvatarCode avatarCode,
                          UUID guestPlayerId, UUID guestSessionId, Instant createdAt, Instant expiresAt,
                          Instant resendAt, String encryptedOtp) {
        @Override public String toString() { return "PendingSignup[credentials=[REDACTED]]"; }
    }
}
