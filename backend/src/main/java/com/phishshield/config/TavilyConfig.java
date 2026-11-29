package com.phishshield.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * Configuration properties for Tavily Web Search API.
 * Reads TAVILY_* environment variables mapped via application.yml.
 */
@Configuration
@ConfigurationProperties(prefix = "app.tavily")
public class TavilyConfig {

    public static final String DEFAULT_API_URL = "https://api.tavily.com/search";
    public static final int DEFAULT_MAX_RESULTS = 5;
    public static final String DEFAULT_SEARCH_DEPTH = "basic";
    public static final int DEFAULT_TIMEOUT_SECONDS = 15;

    private boolean enabled = true;
    private String apiKey = "";
    private String apiUrl = DEFAULT_API_URL;
    private int maxResults = DEFAULT_MAX_RESULTS;
    private String searchDepth = DEFAULT_SEARCH_DEPTH;
    private int timeoutSeconds = DEFAULT_TIMEOUT_SECONDS;

    public TavilyConfig() {}

    public TavilyConfig(boolean enabled, String apiKey, String apiUrl,
                        int maxResults, String searchDepth, int timeoutSeconds) {
        this.enabled = enabled;
        this.apiKey = apiKey != null ? apiKey : "";
        this.apiUrl = (apiUrl != null && !apiUrl.isBlank()) ? apiUrl.trim() : DEFAULT_API_URL;
        this.maxResults = maxResults > 0 ? maxResults : DEFAULT_MAX_RESULTS;
        this.searchDepth = (searchDepth != null && !searchDepth.isBlank()) ? searchDepth.trim() : DEFAULT_SEARCH_DEPTH;
        this.timeoutSeconds = timeoutSeconds > 0 ? timeoutSeconds : DEFAULT_TIMEOUT_SECONDS;
    }

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }

    public String getApiKey() { return apiKey; }
    public void setApiKey(String apiKey) { this.apiKey = apiKey != null ? apiKey : ""; }

    public String getApiUrl() { return apiUrl; }
    public void setApiUrl(String apiUrl) { this.apiUrl = apiUrl; }

    public int getMaxResults() { return maxResults; }
    public void setMaxResults(int maxResults) { this.maxResults = maxResults; }

    public String getSearchDepth() { return searchDepth; }
    public void setSearchDepth(String searchDepth) { this.searchDepth = searchDepth; }

    public int getTimeoutSeconds() { return timeoutSeconds; }
    public void setTimeoutSeconds(int timeoutSeconds) { this.timeoutSeconds = timeoutSeconds; }

    public boolean hasValidApiKey() {
        return apiKey != null && !apiKey.trim().isEmpty() && !apiKey.trim().contains("your_");
    }

    public boolean isConfigured() {
        return enabled && hasValidApiKey();
    }

    public String resolveApiUrl() {
        return (apiUrl != null && !apiUrl.trim().isEmpty()) ? apiUrl.trim() : DEFAULT_API_URL;
    }

    public int resolveMaxResults(Integer override) {
        int val = (override != null && override > 0) ? override : maxResults;
        return Math.max(1, Math.min(val, 10));
    }

    public String resolveSearchDepth() {
        if (searchDepth != null && "advanced".equalsIgnoreCase(searchDepth.trim())) {
            return "advanced";
        }
        return DEFAULT_SEARCH_DEPTH;
    }

    public int getTimeoutMs() {
        return Math.max(1, timeoutSeconds) * 1000;
    }

    public String getMaskedApiKey() {
        if (apiKey == null || apiKey.isBlank()) return "none";
        String trimmed = apiKey.trim();
        if (trimmed.length() <= 8) return "tvly-***";
        return trimmed.substring(0, 5) + "***" + trimmed.substring(trimmed.length() - 4);
    }
}
