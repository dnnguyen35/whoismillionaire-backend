package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PasswordRecoveryProperties;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.UUID;

@Component
public class ResetMailCipher {
    private final SecretKey key;
    private final SecureRandom random;

    public ResetMailCipher(PasswordRecoveryProperties properties, Environment environment, SecureRandom random) {
        this.random = random;
        boolean production = environment.acceptsProfiles(Profiles.of("prod"))
                || !environment.acceptsProfiles(Profiles.of("dev", "test"));
        byte[] bytes;
        try {
            if (properties.encryptionKey() == null || properties.encryptionKey().isBlank()) {
                if (production) throw new IllegalArgumentException();
                bytes = new byte[32]; random.nextBytes(bytes);
            } else bytes = Base64.getDecoder().decode(properties.encryptionKey());
            if (bytes.length != 32) throw new IllegalArgumentException();
        } catch (IllegalArgumentException exception) {
            throw new IllegalStateException("PASSWORD_RESET_MAIL_KEY must encode exactly 32 random bytes outside dev/test");
        }
        if (production && !properties.resetUrl().startsWith("https://")) {
            throw new IllegalStateException("Production password reset URL must use HTTPS");
        }
        key = new SecretKeySpec(bytes, "AES");
    }

    public String protect(String credential, UUID tokenId) {
        try {
            byte[] nonce = new byte[12]; random.nextBytes(nonce);
            var cipher = cipher(Cipher.ENCRYPT_MODE, nonce, tokenId);
            byte[] payload = cipher.doFinal(credential.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(ByteBuffer.allocate(12 + payload.length)
                    .put(nonce).put(payload).array());
        } catch (GeneralSecurityException exception) { throw new AppException(ErrorCode.INTERNAL_ERROR); }
    }

    public String reveal(String encrypted, UUID tokenId) {
        try {
            if (encrypted == null || encrypted.length() > 256) throw new IllegalArgumentException();
            var data = ByteBuffer.wrap(Base64.getUrlDecoder().decode(encrypted));
            if (data.remaining() < 29) throw new IllegalArgumentException();
            byte[] nonce = new byte[12]; data.get(nonce);
            byte[] payload = new byte[data.remaining()]; data.get(payload);
            return new String(cipher(Cipher.DECRYPT_MODE, nonce, tokenId).doFinal(payload), StandardCharsets.US_ASCII);
        } catch (GeneralSecurityException | IllegalArgumentException exception) { throw new AppException(ErrorCode.INTERNAL_ERROR); }
    }

    private Cipher cipher(int mode, byte[] nonce, UUID tokenId) throws GeneralSecurityException {
        var cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, key, new GCMParameterSpec(128, nonce));
        cipher.updateAAD(tokenId.toString().getBytes(StandardCharsets.US_ASCII));
        return cipher;
    }
}
