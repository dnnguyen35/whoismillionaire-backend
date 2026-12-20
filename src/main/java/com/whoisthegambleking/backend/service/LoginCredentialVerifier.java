package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import java.util.Objects;

@Component
public class LoginCredentialVerifier {
    private final PasswordEncoder passwordEncoder;
    private final String dummyHash;

    public LoginCredentialVerifier(PasswordEncoder passwordEncoder) {
        this.passwordEncoder = Objects.requireNonNull(passwordEncoder, "passwordEncoder");
        this.dummyHash = passwordEncoder.encode("Missing account dummy password");
    }

    // A null stored hash means no identity; callers must still check account state.
    public boolean matches(String password, String storedHash) {
        validateInput(password);
        if (storedHash != null && storedHash.isEmpty()) {
            throw new AppException(ErrorCode.INTERNAL_ERROR);
        }
        try {
            String hash = storedHash == null ? dummyHash : storedHash;
            // The configured Argon2 encoder parses here without logging malformed hashes.
            // No rehash is performed; password-policy upgrades belong to a later task.
            passwordEncoder.upgradeEncoding(hash);
            boolean matched = passwordEncoder.matches(password, hash);
            return storedHash != null && matched;
        } catch (RuntimeException exception) {
            // Encoder messages/causes can contain the stored hash; do not propagate them.
            throw new AppException(ErrorCode.INTERNAL_ERROR);
        }
    }

    void validateInput(String password) {
        if (password == null || password.length() > 256) {
            throw new AppException(ErrorCode.VALIDATION_ERROR);
        }
        for (int index = 0; index < password.length();) {
            int point = password.codePointAt(index);
            if (Character.getType(point) == Character.SURROGATE) {
                throw new AppException(ErrorCode.VALIDATION_ERROR);
            }
            index += Character.charCount(point);
        }
    }
}
