package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.RateLimitProperties;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.RateLimitOperation;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.exception.RateLimitExceededException;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.data.redis.serializer.SerializationException;
import org.springframework.stereotype.Service;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

@Service
public class RedisRateLimitService {
    private final StringRedisTemplate redis;
    private final RedisScript<List> script;
    private final RateLimitProperties properties;

    public RedisRateLimitService(StringRedisTemplate redis, RedisScript<List> script, RateLimitProperties properties) {
        this.redis = redis;
        this.script = script;
        this.properties = properties;
    }

    // Invoke before request validation/DB transactions. Only pass the trusted server's
    // remote address; this service never reads forwarded headers or accepts raw keys.
    public Allowance requireAllowance(RateLimitOperation operation, String remoteAddress) {
        if (operation == null) throw new AppException(ErrorCode.INVALID_REQUEST);
        var policy = switch (operation) {
            case GUEST -> properties.guest();
            case LOGIN -> properties.login();
            case REGISTER -> properties.register();
            case REFRESH -> properties.refresh();
            case PASSWORD_RESET -> properties.passwordReset();
            case QUESTION_REPORT -> properties.questionReport();
        };
        String key = properties.namespace() + ":" + operation.getKey() + ":" + addressDigest(remoteAddress);
        long windowMillis = policy.window().toMillis();
        Object reply;
        try {
            reply = redis.execute(script, List.of(key), Integer.toString(policy.limit()), Long.toString(windowMillis));
        } catch (DataAccessException | SerializationException exception) {
            // Translate Redis boundary errors without leaking connection/script details.
            // Never retry an ambiguous timeout or fall back to a local counter.
            throw unavailable();
        }
        if (!(reply instanceof List<?> result) || result.size() != 3 || !(result.get(0) instanceof Long allowed)
                || !(result.get(1) instanceof Long remaining) || !(result.get(2) instanceof Long ttl)
                || ttl < 1 || ttl > windowMillis || remaining < 0 || remaining >= policy.limit()) {
            throw unavailable();
        }
        long seconds = (ttl + 999) / 1000;
        if (allowed == 0 && remaining == 0) throw new RateLimitExceededException(seconds);
        if (allowed != 1) throw unavailable();
        return new Allowance(remaining.intValue(), seconds);
    }

    private String addressDigest(String address) {
        byte[] bytes = parseAddress(address);
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is required");
        }
    }

    private byte[] parseAddress(String address) {
        if (address == null || address.isEmpty() || address.length() > 64) {
            throw new AppException(ErrorCode.INVALID_REQUEST);
        }
        if (address.indexOf(':') >= 0) {
            String literal = address;
            int scope = literal.indexOf('%');
            if (scope >= 0) {
                if (!literal.substring(scope + 1).matches("[A-Za-z0-9_-]{1,16}")) {
                    throw new AppException(ErrorCode.INVALID_REQUEST);
                }
                literal = literal.substring(0, scope);
            }
            // A colon and this numeric-only allowlist guarantee literal parsing, no DNS.
            if (!literal.matches("[0-9a-fA-F:.]{2,45}")) throw new AppException(ErrorCode.INVALID_REQUEST);
            try {
                return InetAddress.getByName(literal).getAddress();
            } catch (UnknownHostException exception) {
                throw new AppException(ErrorCode.INVALID_REQUEST);
            }
        }
        String[] parts = address.split("\\.", -1);
        if (parts.length != 4) throw new AppException(ErrorCode.INVALID_REQUEST);
        byte[] bytes = new byte[4];
        for (int index = 0; index < parts.length; index++) {
            if (!parts[index].matches("[0-9]{1,3}")) throw new AppException(ErrorCode.INVALID_REQUEST);
            int part = Integer.parseInt(parts[index]);
            if (part > 255) throw new AppException(ErrorCode.INVALID_REQUEST);
            bytes[index] = (byte) part;
        }
        return bytes;
    }

    private AppException unavailable() { return new AppException(ErrorCode.RATE_LIMIT_UNAVAILABLE); }

    public record Allowance(int remaining, long resetAfterSeconds) {}
}
