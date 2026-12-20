package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.dto.response.ApiResponse.ValidationDetail;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import org.springframework.stereotype.Component;

import java.net.IDN;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

@Component
public class CredentialValidator {
    private static final Pattern LOCAL_PART = Pattern.compile(
            "[a-z0-9!#$%&'*+/=?^_`{|}~-]+(?:\\.[a-z0-9!#$%&'*+/=?^_`{|}~-]+)*");
    private static final Pattern DOMAIN_LABEL = Pattern.compile(
            "[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?");

    public String normalizeEmail(String email) {
        if (email == null || email.length() > 512) {
            throw invalidEmail();
        }
        String normalized = email.strip().toLowerCase(Locale.ROOT);
        if (normalized.length() > 254 || normalized.chars().anyMatch(c -> c > 127)) {
            throw invalidEmail();
        }
        int separator = normalized.indexOf('@');
        if (separator < 1 || separator > 64 || separator != normalized.lastIndexOf('@')
                || !LOCAL_PART.matcher(normalized.substring(0, separator)).matches()) {
            throw invalidEmail();
        }
        String domain = normalized.substring(separator + 1);
        String[] labels = domain.split("\\.", -1);
        if (labels.length < 2 || domain.chars().allMatch(c -> c == '.' || c >= '0' && c <= '9')) {
            throw invalidEmail();
        }
        for (String label : labels) {
            if (!DOMAIN_LABEL.matcher(label).matches() || !validAsciiLabel(label)) {
                throw invalidEmail();
            }
        }
        return normalized;
    }

    // Only validate new passwords here; login must not reapply future creation policies.
    // Return nothing so callers cannot mistake validation for secret normalization.
    public void validatePassword(String password) {
        if (password == null || password.length() > 256) {
            throw invalidPassword();
        }
        int count = 0;
        boolean hasNonSpace = false;
        for (int index = 0; index < password.length();) {
            int point = password.codePointAt(index);
            int type = Character.getType(point);
            if (type == Character.SURROGATE || type == Character.CONTROL) {
                throw invalidPassword();
            }
            hasNonSpace |= !Character.isWhitespace(point) && !Character.isSpaceChar(point);
            count++;
            index += Character.charCount(point);
        }
        if (count < 15 || count > 128 || !hasNonSpace) {
            throw invalidPassword();
        }
    }

    private boolean validAsciiLabel(String label) {
        if (!label.startsWith("xn--")) {
            return true;
        }
        String unicode = IDN.toUnicode(label);
        try {
            return !unicode.equals(label)
                    && IDN.toASCII(unicode, IDN.USE_STD3_ASCII_RULES).equals(label);
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }

    private AppException invalidEmail() {
        return invalid("email", "Email must be a valid supported address of at most 254 ASCII characters");
    }

    private AppException invalidPassword() {
        return invalid("password", "Password must contain 15 to 128 Unicode code points, with no controls or malformed Unicode, and cannot be all whitespace");
    }

    private AppException invalid(String field, String message) {
        return new AppException(ErrorCode.VALIDATION_ERROR, ErrorCode.VALIDATION_ERROR.getMessage(),
                List.of(new ValidationDetail(field, message)));
    }
}
