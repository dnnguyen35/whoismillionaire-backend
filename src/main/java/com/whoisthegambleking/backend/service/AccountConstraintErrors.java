package com.whoisthegambleking.backend.service;

import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;

import java.util.regex.Pattern;

// Shared only by account-creating services. Never inspect SQL/error text.
final class AccountConstraintErrors {
    private static final Pattern EMAIL_CONSTRAINT = Pattern.compile(
            "(?:PUBLIC\\.)?UQ_ACCOUNTS_EMAIL(?:_INDEX_[0-9A-F]+"
                    + "| INDEX (?:PUBLIC\\.)?UQ_ACCOUNTS_EMAIL_INDEX_[0-9A-F]+)?", Pattern.CASE_INSENSITIVE);

    private AccountConstraintErrors() {}

    static boolean isEmailConflict(DataIntegrityViolationException exception) {
        Throwable cause = exception;
        for (int depth = 0; cause != null && depth < 16; depth++, cause = cause.getCause()) {
            if (cause instanceof ConstraintViolationException violation
                    && "23505".equals(violation.getSQLState())) {
                String name = violation.getConstraintName();
                return name != null && name.length() <= 128 && EMAIL_CONSTRAINT.matcher(name).matches();
            }
        }
        return false;
    }
}
