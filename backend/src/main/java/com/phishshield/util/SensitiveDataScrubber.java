package com.phishshield.util;

import java.util.regex.Pattern;

/**
 * Utility for scrubbing payment card numbers, OTPs, PINs, CVVs, and auth tokens
 * prior to database persistence and audit logging.
 */
public final class SensitiveDataScrubber {

    private static final Pattern CARD_NUMBER_PATTERN = Pattern.compile("\\b(?:\\d[ -]*?){13,19}\\b");
    private static final Pattern OTP_PIN_PATTERN = Pattern.compile("(?i)\\b(?:otp|pin|cvv|cvc|code|password)\\s*(?:is|was|[:=])?\\s*(\\d{4,8})\\b");
    private static final Pattern CVV_PATTERN = Pattern.compile("(?i)\\b(?:cvv|cvc)\\s*(?:is|was|[:=])?\\s*(\\d{3,4})\\b");
    private static final Pattern ALPHANUMERIC_PASSWORD_PATTERN = Pattern.compile("(?i)\\b(?:password|passcode|secret\\s*key)\\s*(?:is|was|[:=])\\s*(\\S{4,64})");
    private static final Pattern AUTH_TOKEN_PATTERN = Pattern.compile("(?i)Bearer\\s+[a-zA-Z0-9_.-]+");
    private static final Pattern API_KEY_PATTERN = Pattern.compile("(?i)(?:key|secret|token|api_key|apikey)\\s*[=:]\\s*[a-zA-Z0-9_.-]+");
    private static final Pattern PROVIDER_KEY_PATTERN = Pattern.compile("\\b(?:gsk_[A-Za-z0-9_-]{10,}|tvly-[A-Za-z0-9_-]{10,}|AIza[A-Za-z0-9_-]{10,}|sk-[A-Za-z0-9_-]{16,})\\b");

    private SensitiveDataScrubber() {}

    public static String scrub(String input) {
        if (input == null) return "";
        String sanitized = input.trim();
        sanitized = CARD_NUMBER_PATTERN.matcher(sanitized).replaceAll("[REDACTED_CARD_NUMBER]");
        sanitized = PROVIDER_KEY_PATTERN.matcher(sanitized).replaceAll("[REDACTED_API_KEY]");
        sanitized = AUTH_TOKEN_PATTERN.matcher(sanitized).replaceAll("Bearer [REDACTED]");
        sanitized = API_KEY_PATTERN.matcher(sanitized).replaceAll("key=[REDACTED]");
        sanitized = OTP_PIN_PATTERN.matcher(sanitized).replaceAll("OTP/PIN: [REDACTED_SECRET]");
        sanitized = CVV_PATTERN.matcher(sanitized).replaceAll("CVV: [REDACTED_SECRET]");
        sanitized = ALPHANUMERIC_PASSWORD_PATTERN.matcher(sanitized).replaceAll("password: [REDACTED_SECRET]");
        return sanitized;
    }
}
