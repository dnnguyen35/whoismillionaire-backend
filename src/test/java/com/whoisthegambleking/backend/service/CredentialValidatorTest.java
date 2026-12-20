package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.http.HttpStatus;

import java.util.Arrays;
import java.util.Locale;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

class CredentialValidatorTest {
    private final CredentialValidator validator = new CredentialValidator();

    @Test
    void canonicalizesCaseAndSurroundingStripWhitespaceWithoutRewritingAliases() {
        assertThat(validator.normalizeEmail("\u2003 User.Name+Tag@EXAMPLE.TEST \u2003"))
                .isEqualTo("user.name+tag@example.test");
        assertThat(validator.normalizeEmail("user.name+tag@example.test"))
                .isNotEqualTo(validator.normalizeEmail("username@example.test"));
    }

    @Test
    @ResourceLock("default-locale")
    void normalizationDoesNotDependOnTurkishDefaultLocale() {
        Locale previous = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));
            assertThat(validator.normalizeEmail("IDENTITY@EXAMPLE.TEST"))
                    .isEqualTo("identity@example.test");
        } finally {
            Locale.setDefault(previous);
        }
    }

    static Stream<String> validEmails() {
        return Stream.of("a@b.co", "!#$%&'*+-/=?^_`{|}~@example.test",
                "a.b.c@example.test", "a@sub-domain.example.test", "a@xn--bcher-kva.test",
                "a".repeat(64) + "@example.test",
                "a@" + "b".repeat(63) + ".test",
                "a".repeat(64) + "@" + "b".repeat(63) + "." + "c".repeat(63) + "." + "d".repeat(61),
                " ".repeat(249) + "a@example.test" + " ".repeat(249));
    }

    @ParameterizedTest
    @MethodSource("validEmails")
    void acceptsSupportedEmailBoundaries(String input) {
        String email = validator.normalizeEmail(input);
        assertThat(email).isEqualTo(input.strip().toLowerCase(Locale.ROOT));
        assertThat(email.length()).isLessThanOrEqualTo(254);
        assertThat(validator.normalizeEmail(email)).isEqualTo(email);
    }

    static Stream<String> invalidEmails() {
        return Arrays.asList(null, "", " ", "no-at.test", "@example.test", "a@", "a@@example.test",
                ".a@example.test", "a.@example.test", "a..b@example.test", "\"a\"@example.test",
                "a b@example.test", "a\tb@example.test", "a\nb@example.test", "a\u0000@example.test",
                "a\u00a0@example.test", "a@localhost", "a@example..test", "a@.example.test",
                "a@example.test.", "a@-example.test", "a@example-.test", "a@exam_ple.test",
                "a@[127.0.0.1]", "a@127.0.0.1", "a@[::1]", "a@xn--a.test",
                "người@example.test", "a@bücher.test", "a\uD800@example.test", "a\uDC00@example.test",
                "a".repeat(65) + "@example.test", "a@" + "b".repeat(64) + ".test",
                "a".repeat(64) + "@" + "b".repeat(63) + "." + "c".repeat(63) + "." + "d".repeat(62),
                " ".repeat(250) + "a@example.test" + " ".repeat(249)) .stream();
    }

    @ParameterizedTest
    @MethodSource("invalidEmails")
    void rejectsMalformedOrOversizedEmailWithSafeFieldError(String input) {
        assertSafeFailure(() -> validator.normalizeEmail(input), "email", input);
    }

    static Stream<String> validPasswords() {
        return Stream.of("a".repeat(15), "a".repeat(128), "a".repeat(14) + " ",
                " " + "a".repeat(14), "mật khẩu đủ dài và có dấu", "😀".repeat(15),
                "😀".repeat(128), "e\u0301".repeat(15), "A" + "\u00a0".repeat(14),
                "a".repeat(14) + "\u200D");
    }

    @ParameterizedTest
    @MethodSource("validPasswords")
    void acceptsPasswordBoundariesWithoutCompositionRequirements(String input) {
        assertThatCode(() -> validator.validatePassword(input)).doesNotThrowAnyException();
    }

    static Stream<String> invalidPasswords() {
        return Arrays.asList(null, "", "a".repeat(14), "a".repeat(129), "a".repeat(257),
                "😀".repeat(14), "😀".repeat(129), " ".repeat(15), "\u00a0".repeat(15),
                "\u2003".repeat(15), "a".repeat(15) + "\n", "a".repeat(15) + "\t",
                "a".repeat(15) + "\r", "a".repeat(15) + "\u0000", "a".repeat(15) + "\u007f",
                "a".repeat(15) + "\u0085", "a".repeat(15) + "\uD800", "a".repeat(15) + "\uDC00")
                .stream();
    }

    @ParameterizedTest
    @MethodSource("invalidPasswords")
    void rejectsInvalidPasswordsWithSafeFieldError(String input) {
        assertSafeFailure(() -> validator.validatePassword(input), "password", input);
    }

    private void assertSafeFailure(Runnable operation, String field, String rejected) {
        AppException error = catchThrowableOfType(AppException.class, operation::run);
        assertThat(error).isNotNull();
        assertThat(error.getErrorCode()).isEqualTo(ErrorCode.VALIDATION_ERROR);
        assertThat(error.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(error.getMessage()).isEqualTo(ErrorCode.VALIDATION_ERROR.getMessage());
        assertThat(error.getCause()).isNull();
        assertThat(error.getDetails()).singleElement().satisfies(detail -> {
            assertThat(detail.field()).isEqualTo(field);
            assertThat(detail.message()).isNotBlank();
            if (rejected != null && !rejected.isBlank()) {
                assertThat(detail.message()).doesNotContain(rejected);
            }
        });
    }
}
