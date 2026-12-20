package com.whoisthegambleking.backend.support;

import com.whoisthegambleking.backend.service.PendingSignupService;
import com.whoisthegambleking.backend.service.RefreshCredentialService;
import com.whoisthegambleking.backend.service.ResetMailCipher;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import tools.jackson.databind.json.JsonMapper;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/** Stateful protocol replies at the mocked Redis boundary for HTTP/DB tests.
 * This does not execute Lua or prove real Redis atomicity/expiration semantics. */
public final class SignupRedisFixture {
    private final JsonMapper json = JsonMapper.builder().build();
    private final Map<String, Entry> entries = new HashMap<>();
    private final Map<String, String> emails = new HashMap<>();
    public boolean failFinish;
    public boolean failRelease;

    public SignupRedisFixture(StringRedisTemplate redis, RedisScript<List> script) {
        when(redis.execute(eq(script), anyList(), any(Object[].class))).thenAnswer(call ->
                execute(call.getArgument(1), java.util.Arrays.copyOfRange(call.getArguments(), 2, call.getArguments().length)));
    }

    // Lifecycle tests can delay a request before this mocked atomic boundary.
    public synchronized List<String> execute(List<String> keys, Object[] args) {
        String operation = (String)args[0]; long now = Long.parseLong((String)args[1]); String binding = (String)args[2];
        String key = keys.getFirst(); var entry = entries.get(key);
        if (entry != null && now >= entry.expires) { entries.remove(key); emails.remove(entry.emailKey); entry = null; }
        if (operation.equals("CREATE")) {
            var reserved = entries.get(emails.get(keys.get(1)));
            if (entry != null || reserved != null && reserved.expires > now) return List.of("EXISTS");
            entry = new Entry(); entry.payload = (String)args[3]; entry.proof = (String)args[4];
            entry.expires = Long.parseLong((String)args[5]); entry.resend = now + 60000; entry.binding = binding;
            entry.emailKey = keys.get(1); entries.put(key, entry); emails.put(entry.emailKey, key);
        }
        if (entry == null) return List.of("INVALID");
        if (!entry.binding.equals(binding)) return List.of("FORBIDDEN");
        if (operation.equals("RELEASE") || operation.equals("FINISH")) {
            if (operation.equals("FINISH") && failFinish || operation.equals("RELEASE") && failRelease)
                throw new org.springframework.dao.QueryTimeoutException("test Redis unavailable");
            if (!entry.state.equals("CLAIMED") || !java.util.Objects.equals(entry.claim, args[3])) return List.of("BUSY");
            if (operation.equals("FINISH")) { entries.remove(key); emails.remove(entry.emailKey); }
            else { entry.state = "OPEN"; entry.claim = null; }
            return List.of("DONE");
        }
        if (operation.equals("RECOVER")) {
            if (!entry.state.equals("CLAIMED")) return List.of("BUSY");
            if (!entry.proof.equals(args[3])) return List.of("OTP_INVALID");
            return List.of("OK", entry.payload, entry.claim);
        }
        if (entry.state.equals("CLAIMED")) return List.of("BUSY");
        if (!entry.state.equals("OPEN")) return List.of("OTP_INVALID");
        if (operation.equals("CLAIM")) {
            if (!entry.proof.equals(args[3])) {
                if (++entry.attempts >= 5) entry.state = "LOCKED";
                return List.of("OTP_INVALID");
            }
            entry.state = "CLAIMED"; entry.claim = (String)args[4];
            return List.of("OK", entry.payload, entry.claim);
        }
        var value = json.readValue(entry.payload, PendingSignupService.Pending.class);
        if (operation.equals("UPDATE")) {
            value = new PendingSignupService.Pending(value.signupId(), value.email(), (String)args[3], value.nickname(), value.avatarCode(),
                    value.guestPlayerId(), value.guestSessionId(), value.createdAt(), value.expiresAt(), value.resendAt(), value.encryptedOtp());
            entry.payload = json.writeValueAsString(value);
        } else if (operation.equals("RESEND")) {
            if (now < entry.resend) return List.of("COOLDOWN", Long.toString(entry.resend - now));
            entry.resend = Math.min(entry.expires, now + 60000);
            value = new PendingSignupService.Pending(value.signupId(), value.email(), value.passwordHash(), value.nickname(), value.avatarCode(),
                    value.guestPlayerId(), value.guestSessionId(), value.createdAt(), value.expiresAt(),
                    java.time.Instant.parse((String)args[3]), value.encryptedOtp());
            entry.payload = json.writeValueAsString(value);
        }
        return List.of("OK", entry.payload, "");
    }

    public synchronized PendingSignupService.Pending pending(String cookie, RefreshCredentialService secrets) {
        var entry = entries.entrySet().stream().filter(e -> e.getKey().endsWith(secrets.hash(cookie))).findFirst().orElseThrow().getValue();
        return json.readValue(entry.payload, PendingSignupService.Pending.class);
    }
    public String otp(String cookie, RefreshCredentialService secrets, ResetMailCipher cipher) {
        var pending = pending(cookie, secrets);
        return cipher.reveal(pending.encryptedOtp(), pending.signupId());
    }
    public synchronized void allowResend(String cookie, RefreshCredentialService secrets) {
        entries.entrySet().stream().filter(e -> e.getKey().endsWith(secrets.hash(cookie))).findFirst().orElseThrow().getValue().resend = 0;
    }
    public synchronized void expire(String cookie, RefreshCredentialService secrets) {
        entries.entrySet().stream().filter(e -> e.getKey().endsWith(secrets.hash(cookie))).findFirst().orElseThrow().getValue().expires = 0;
    }
    public synchronized int size() { return entries.size(); }
    private static final class Entry {
        String payload; String proof; String binding; String emailKey; String claim;
        long expires; long resend; int attempts; String state = "OPEN";
    }
}
