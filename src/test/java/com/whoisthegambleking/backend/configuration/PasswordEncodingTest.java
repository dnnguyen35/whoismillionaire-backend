package com.whoisthegambleking.backend.configuration;

import com.whoisthegambleking.backend.service.CredentialValidator;
import com.whoisthegambleking.backend.service.LoginCredentialVerifier;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.security.crypto.password.DelegatingPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

class PasswordEncodingTest {
    private final PasswordEncoder encoder = new PasswordEncodingConfiguration().passwordEncoder();
    private final CredentialValidator validator = new CredentialValidator();

    @Test
    void usesRealArgon2idWithRandomSaltAndConfiguredParametersWithinStorageLimit() {
        String password = "correct horse battery staple";
        String first = encoder.encode(password);
        String second = encoder.encode(password);

        assertThat(encoder).isInstanceOf(DelegatingPasswordEncoder.class);
        assertThat(first).startsWith("{argon2id}$argon2id$v=19$m=19456,t=2,p=1$");
        assertThat(first).hasSizeLessThanOrEqualTo(255).isNotEqualTo(second).doesNotContain(password);
        String[] parts = first.substring("{argon2id}".length()).split("\\$");
        assertThat(Base64.getDecoder().decode(parts[4])).hasSize(16);
        assertThat(Base64.getDecoder().decode(parts[5])).hasSize(32);
        assertThat(encoder.matches(password, first)).isTrue();
        assertThat(encoder.matches(password, second)).isTrue();
        assertThat(encoder.matches("wrong password", first)).isFalse();
        assertThat(encoder.upgradeEncoding(first)).isFalse();
    }

    @Test
    void preservesSpacesCaseAndUnicodeNormalizationDifferences() {
        String password = " Mật khẩu Tiếng Việt ";
        String decomposed = Normalizer.normalize(password, Normalizer.Form.NFD);
        validator.validatePassword(password);
        validator.validatePassword(decomposed);
        String hash = encoder.encode(password);
        assertThat(encoder.matches(password, hash)).isTrue();
        assertThat(encoder.matches(password.strip(), hash)).isFalse();
        assertThat(encoder.matches(password.toLowerCase(java.util.Locale.ROOT), hash)).isFalse();
        assertThat(encoder.matches(decomposed, hash)).isFalse();
    }

    @Test
    void supportsMaximumSupplementaryPasswordWithoutUtf8Truncation() {
        String password = "😀".repeat(128);
        validator.validatePassword(password);
        assertThat(password.getBytes(StandardCharsets.UTF_8)).hasSize(512);
        String hash = encoder.encode(password);
        assertThat(hash).hasSizeLessThanOrEqualTo(255);
        assertThat(encoder.matches(password, hash)).isTrue();
        assertThat(encoder.matches("😀".repeat(127) + "😁", hash)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"plaintext", "{noop}plaintext", "{bcrypt}invalid", "{unknown}invalid"})
    void rejectsMissingOrUnregisteredAlgorithmWithoutFallback(String hash) {
        assertThatThrownBy(() -> encoder.matches("a valid password", hash))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void malformedRegisteredHashCannotAuthenticate() {
        assertThat(encoder.matches("a valid password", "{argon2id}malformed")).isFalse();
    }

    @Test
    void loginVerifierPreservesExactPasswordAndSupportsLegacyShortPasswords() {
        var verifier = new LoginCredentialVerifier(encoder);
        String password = " Mật khẩu Tiếng Việt ";
        String hash = encoder.encode(password);
        assertThat(verifier.matches(password, hash)).isTrue();
        assertThat(verifier.matches(password.strip(), hash)).isFalse();
        assertThat(verifier.matches(password.toLowerCase(java.util.Locale.ROOT), hash)).isFalse();
        assertThat(verifier.matches(Normalizer.normalize(password, Normalizer.Form.NFD), hash)).isFalse();
        assertThat(verifier.matches("x", encoder.encode("x"))).isTrue();
        assertThat(verifier.matches("", hash)).isFalse();
        assertThat(verifier.matches("Missing account dummy password", null)).isFalse();
    }

    @Test
    void loginVerifierAcceptsMaximumSupplementaryPasswordWithoutTruncation() {
        var verifier = new LoginCredentialVerifier(encoder);
        String password = "😀".repeat(128);
        String hash = encoder.encode(password);
        assertThat(verifier.matches(password, hash)).isTrue();
        assertThat(verifier.matches("😀".repeat(127) + "😁", hash)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "plaintext", "{noop}plaintext", "{bcrypt}invalid", "{unknown}invalid",
            "{argon2id}malformed", "{argon2id}$argon2id$v=secret$m=19456,t=2,p=1$c2FsdA$aGFzaA"})
    void loginVerifierRejectsBadStoredEncodingWithSafeError(String hash) {
        var verifier = new LoginCredentialVerifier(encoder);
        AppException error = catchThrowableOfType(AppException.class,
                () -> verifier.matches("private-password", hash));
        assertThat(error).hasMessage(ErrorCode.INTERNAL_ERROR.getMessage()).hasNoCause();
        assertThat(error.getErrorCode()).isEqualTo(ErrorCode.INTERNAL_ERROR);
        assertThat(error.getDetails()).isEmpty();
    }
}
