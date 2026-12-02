package com.mesh_suite.security;

import com.mesh_suite.exception.BadRequestException;

import java.util.regex.Pattern;

/**
 * Green Account credentials: a complex password, or a 4–6 digit numeric PIN.
 */
public final class PasswordPolicy {

    public static final String REGEX =
            "^(?:(?=.*[a-z])(?=.*[A-Z])(?=.*\\d)(?=.*[^A-Za-z0-9]).{8,}|\\d{4,6})$";

    public static final String MESSAGE =
            "Use a 4-6 digit PIN, or a password of at least 8 characters with uppercase, lowercase, a number, and a special character";

    private static final Pattern PATTERN = Pattern.compile(REGEX);

    private PasswordPolicy() {
    }

    public static boolean isValid(String password) {
        return password != null && PATTERN.matcher(password).matches();
    }

    public static void require(String password) {
        if (!isValid(password)) {
            throw new BadRequestException(MESSAGE);
        }
    }
}
