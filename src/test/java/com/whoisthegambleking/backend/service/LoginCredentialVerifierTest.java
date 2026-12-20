package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.Arrays;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class LoginCredentialVerifierTest {
    @Mock
    private PasswordEncoder encoder;
    private LoginCredentialVerifier verifier;

    @BeforeEach
    void setUp() {
        when(encoder.encode(anyString())).thenReturn("dummy-hash");
        verifier = new LoginCredentialVerifier(encoder);
        verify(encoder).encode("Missing account dummy password");
        clearInvocations(encoder);
    }

    static Stream<String> invalidPasswords() {
        return Arrays.asList(null, "a".repeat(257), "prefix\uD800suffix").stream();
    }

    @ParameterizedTest
    @MethodSource("invalidPasswords")
    void rejectsInvalidInputBeforeCallingEncoder(String password) {
        AppException error = catchThrowableOfType(AppException.class,
                () -> verifier.matches(password, "stored-hash"));
        assertSafeError(error, ErrorCode.VALIDATION_ERROR);
        verifyNoInteractions(encoder);
    }

    static Stream<String> exactPasswords() {
        return Stream.of("", " \nMật khẩu e\u0301 ", "a".repeat(256), "😀".repeat(128));
    }

    @ParameterizedTest
    @MethodSource("exactPasswords")
    void passesExactWellFormedInputWithoutApplyingCreationPolicy(String password) {
        when(encoder.matches(password, "stored-hash")).thenReturn(true);
        assertThat(verifier.matches(password, "stored-hash")).isTrue();
        verify(encoder).upgradeEncoding("stored-hash");
        verify(encoder).matches(password, "stored-hash");
        verifyNoMoreInteractions(encoder);
    }

    @Test
    void wrongPasswordReturnsFalseWithoutEncodingOrWritingAnything() {
        assertThat(verifier.matches("wrong", "stored-hash")).isFalse();
        verify(encoder).upgradeEncoding("stored-hash");
        verify(encoder).matches("wrong", "stored-hash");
        verifyNoMoreInteractions(encoder);
    }

    @Test
    void missingIdentityNeverAuthenticatesEvenWhenDummyMatchesAndHashIsReused() {
        when(encoder.matches("Missing account dummy password", "dummy-hash")).thenReturn(true);
        assertThat(verifier.matches("Missing account dummy password", null)).isFalse();
        assertThat(verifier.matches("different password", null)).isFalse();
        verify(encoder, times(2)).upgradeEncoding("dummy-hash");
        verify(encoder).matches("Missing account dummy password", "dummy-hash");
        verify(encoder).matches("different password", "dummy-hash");
        verify(encoder, never()).encode(anyString());
        verifyNoMoreInteractions(encoder);
    }

    @Test
    void parserFailureIsSafeAndDoesNotReachMatching() {
        when(encoder.upgradeEncoding("corrupt-hash"))
                .thenThrow(new IllegalArgumentException("secret: corrupt-hash"));
        AppException error = catchThrowableOfType(AppException.class,
                () -> verifier.matches("private-password", "corrupt-hash"));
        assertSafeError(error, ErrorCode.INTERNAL_ERROR);
        verify(encoder).upgradeEncoding("corrupt-hash");
        verifyNoMoreInteractions(encoder);
    }

    @Test
    void emptyStoredHashIsCorruptRatherThanMissingIdentity() {
        AppException error = catchThrowableOfType(AppException.class,
                () -> verifier.matches("private-password", ""));
        assertSafeError(error, ErrorCode.INTERNAL_ERROR);
        verifyNoInteractions(encoder);
    }

    @Test
    void matchingFailureDoesNotExposePasswordHashOrEncoderCause() {
        when(encoder.matches("private-password", "private-hash"))
                .thenThrow(new IllegalStateException("private-password private-hash"));
        AppException error = catchThrowableOfType(AppException.class,
                () -> verifier.matches("private-password", "private-hash"));
        assertSafeError(error, ErrorCode.INTERNAL_ERROR);
    }

    private void assertSafeError(AppException error, ErrorCode code) {
        assertThat(error).isNotNull().hasMessage(code.getMessage()).hasNoCause();
        assertThat(error.getErrorCode()).isEqualTo(code);
        assertThat(error.getStatus()).isEqualTo(code.getStatus());
        assertThat(error.getDetails()).isEmpty();
        assertThat(error.getSuppressed()).isEmpty();
    }
}

