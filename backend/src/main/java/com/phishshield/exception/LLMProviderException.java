package com.phishshield.exception;

/**
 * Typed exception representing failures when communicating with an external LLM provider.
 * Automatically sanitizes error messages to prevent credential leakage.
 */
public class LLMProviderException extends RuntimeException {

    public enum ErrorCategory {
        MISSING_CREDENTIALS,
        UNAUTHORIZED,
        RATE_LIMITED,
        MODEL_UNAVAILABLE,
        TIMEOUT,
        NETWORK_ERROR,
        MALFORMED_RESPONSE,
        EMPTY_RESPONSE,
        PROVIDER_ERROR
    }

    private final String provider;
    private final ErrorCategory category;
    private final Integer httpStatus;

    public LLMProviderException(String provider, ErrorCategory category, String message) {
        this(provider, category, null, message, null);
    }

    public LLMProviderException(String provider, ErrorCategory category, Integer httpStatus, String message) {
        this(provider, category, httpStatus, message, null);
    }

    public LLMProviderException(String provider, ErrorCategory category, Integer httpStatus, String message, Throwable cause) {
        super(sanitizeMessage(message), cause);
        this.provider = provider != null ? provider : "llm";
        this.category = category != null ? category : ErrorCategory.PROVIDER_ERROR;
        this.httpStatus = httpStatus;
    }

    public String getProvider() { return provider; }
    public ErrorCategory getCategory() { return category; }
    public Integer getHttpStatus() { return httpStatus; }

    public static String sanitizeMessage(String raw) {
        if (raw == null || raw.isBlank()) {
            return "Unknown LLM provider error";
        }
        String scrubbed = raw
                .replaceAll("(?i)(?:key|token|bearer|secret|authorization)[ =:]+([a-zA-Z0-9_\\-\\.]{6,})", "[REDACTED]")
                .replaceAll("\\b(?:gsk_|tvly-|AIza|sk-)[a-zA-Z0-9_\\-]{6,}", "[REDACTED]");
        return scrubbed.length() > 220 ? scrubbed.substring(0, 217) + "..." : scrubbed;
    }
}
