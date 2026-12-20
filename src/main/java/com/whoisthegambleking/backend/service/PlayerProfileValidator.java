package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.dto.response.ApiResponse.ValidationDetail;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import org.springframework.stereotype.Component;

import java.text.Normalizer;
import java.util.List;

@Component
public class PlayerProfileValidator {
    public String normalizeNickname(String nickname) {
        if (nickname == null || nickname.length() > 256) {
            throw invalidNickname("Nickname is required and raw input must not exceed 256 UTF-16 units");
        }
        for (int index = 0; index < nickname.length();) {
            int point = nickname.codePointAt(index);
            int type = Character.getType(point);
            if (type == Character.SURROGATE || type == Character.CONTROL || type == Character.FORMAT
                    || type == Character.LINE_SEPARATOR || type == Character.PARAGRAPH_SEPARATOR) {
                throw invalidNickname("Nickname contains unsupported characters");
            }
            index += Character.charCount(point);
        }
        String nfc = Normalizer.normalize(nickname, Normalizer.Form.NFC);
        var result = new StringBuilder();
        boolean pendingSpace = false;
        for (int index = 0; index < nfc.length();) {
            int point = nfc.codePointAt(index);
            if (Character.isWhitespace(point) || Character.isSpaceChar(point)) {
                pendingSpace = !result.isEmpty();
            } else {
                if (pendingSpace) result.append(' ');
                result.appendCodePoint(point);
                pendingSpace = false;
            }
            index += Character.charCount(point);
        }
        String normalized = result.toString();
        if (normalized.length() > 40 || normalized.codePointCount(0, normalized.length()) < 2) {
            throw invalidNickname("Nickname must contain at least 2 code points and at most 40 UTF-16 units");
        }
        return normalized;
    }

    private AppException invalidNickname(String message) {
        return new AppException(ErrorCode.VALIDATION_ERROR, ErrorCode.VALIDATION_ERROR.getMessage(),
                List.of(new ValidationDetail("nickname", message)));
    }
}
