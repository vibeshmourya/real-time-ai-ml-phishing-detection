package com.phishshield.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * Configuration properties for the Groq LLM provider (OpenAI-compatible API).
 * Reads GROQ_* environment variables mapped via application.yml.
 */
@Configuration
@ConfigurationProperties(prefix = "app.groq")
public class GroqConfig {

    public static final String DEFAULT_BASE_URL = "https://api.groq.com/openai/v1";
    public static final String DEFAULT_MODEL = "openai/gpt-oss-20b";
    public static final int DEFAULT_TIMEOUT_SECONDS = 30;
    public static final int DEFAULT_MAX_TOKENS = 1024;
    public static final double DEFAULT_TEMPERATURE = 0.3;

    private boolean enabled = true;
    private String apiKey = "";
    private String model = DEFAULT_MODEL;
    private String baseUrl = DEFAULT_BASE_URL;
    private int timeoutSeconds = DEFAULT_TIMEOUT_SECONDS;
    private int maxTokens = DEFAULT_MAX_TOKENS;
    private double temperature = DEFAULT_TEMPERATURE;
    private int maxRetries = 0;

    public GroqConfig() {}

    public GroqConfig(boolean enabled, String apiKey, String model, String baseUrl,
                      int timeoutSeconds, int maxTokens, double temperature) {
        this.enabled = enabled;
        this.apiKey = apiKey != null ? apiKey : "";
        this.model = (model != null && !model.isBlank()) ? model.trim() : DEFAULT_MODEL;
        this.baseUrl = (baseUrl != null && !baseUrl.isBlank()) ? baseUrl.trim() : DEFAULT_BASE_URL;
        this.timeoutSeconds = timeoutSeconds > 0 ? timeoutSeconds : DEFAULT_TIMEOUT_SECONDS;
        this.maxTokens = maxTokens > 0 ? maxTokens : DEFAULT_MAX_TOKENS;
        this.temperature = temperature;
    }

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }

    public String getApiKey() { return apiKey; }
    public void setApiKey(String apiKey) { this.apiKey = apiKey != null ? apiKey : ""; }

    public String getModel() { return model; }
    public void setModel(String model) { this.model = model; }

    public String getBaseUrl() { return baseUrl; }
    public void setBaseUrl(String baseUrl) { this.baseUrl = baseUrl; }

    public int getTimeoutSeconds() { return timeoutSeconds; }
    public void setTimeoutSeconds(int timeoutSeconds) { this.timeoutSeconds = timeoutSeconds; }

    public int getMaxTokens() { return maxTokens; }
    public void setMaxTokens(int maxTokens) { this.maxTokens = maxTokens; }

    public double getTemperature() { return temperature; }
    public void setTemperature(double temperature) { this.temperature = temperature; }

    public int getMaxRetries() { return Math.max(0, Math.min(2, maxRetries)); }
    public void setMaxRetries(int maxRetries) { this.maxRetries = Math.max(0, Math.min(2, maxRetries)); }

    public boolean hasValidApiKey() {
        return apiKey != null && !apiKey.trim().isEmpty() && !apiKey.trim().startsWith("your_");
    }

    public boolean isConfigured() {
        return enabled && hasValidApiKey();
    }

    public String resolveModel() {
        return (model != null && !model.trim().isEmpty()) ? model.trim() : DEFAULT_MODEL;
    }

    /**
     * Resolves the full Groq chat completions endpoint URL from baseUrl.
     */
    public String resolveChatCompletionsUrl() {
        String raw = (baseUrl != null && !baseUrl.trim().isEmpty()) ? baseUrl.trim() : DEFAULT_BASE_URL;
        String trimmed = raw.replaceAll("/+$", "");
        if (trimmed.endsWith("/chat/completions")) {
            return trimmed;
        }
        return trimmed + "/chat/completions";
    }

    public int getTimeoutMs() {
        return Math.max(1, timeoutSeconds) * 1000;
    }
}
