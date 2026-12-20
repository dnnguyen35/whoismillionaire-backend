package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

@Component
public class RefreshCredentialService {
    private final SecureRandom random;

    public RefreshCredentialService(SecureRandom random) {
        this.random = random;
    }

    public String generate() {
        byte[] bytes = new byte[32];
        try {
            random.nextBytes(bytes);
            return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        } catch (RuntimeException exception) {
            throw new AppException(ErrorCode.INTERNAL_ERROR);
        }
    }

    public String hash(String credential) {
        if (credential == null || credential.length() != 43) {
            throw new AppException(ErrorCode.INVALID_REFRESH_TOKEN);
        }
        try {
            byte[] decoded = Base64.getUrlDecoder().decode(credential);
            if (decoded.length != 32 || !Base64.getUrlEncoder().withoutPadding().encodeToString(decoded).equals(credential)) {
                throw new AppException(ErrorCode.INVALID_REFRESH_TOKEN);
            }
        } catch (IllegalArgumentException exception) {
            throw new AppException(ErrorCode.INVALID_REFRESH_TOKEN);
        }
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(credential.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException exception) {
            throw new AppException(ErrorCode.INTERNAL_ERROR);
        }
    }
}
