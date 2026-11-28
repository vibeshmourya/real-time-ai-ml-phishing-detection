package com.phishshield.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Service integrating the Prahar Tavily Search API (Prahar-APIKEY / tvly-*)
 * for live threat intelligence, scam investigation, and web search verification.
 * Features in-memory caching to minimize latency and token consumption.
 */
@Service
public class TavilySearchService {

    private static final Logger log = LoggerFactory.getLogger(TavilySearchService.class);

    @Value("${app.tavily.api-key:${PRAHAR_API_KEY:${TAVILY_API_KEY:}}}")
    private String apiKey;

    @Value("${app.tavily.api-url:${TAVILY_API_URL:https://api.tavily.com/search}}")
    private String apiUrl;

    @Value("${app.tavily.enabled:${TAVILY_ENABLED:true}}")
    private boolean enabled;

    @Value("${app.tavily.timeout-ms:6000}")
    private int timeoutMs;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private RestClient customRestClient;

    // Fast in-memory cache for search queries (30-minute TTL)
    private static class CacheEntry {
        final String jsonResult;
        final Instant expiresAt;

        CacheEntry(String jsonResult, Duration ttl) {
            this.jsonResult = jsonResult;
            this.expiresAt = Instant.now().plus(ttl);
        }

        boolean isExpired() {
            return Instant.now().isAfter(expiresAt);
        }
    }

    private final Map<String, CacheEntry> queryCache = new ConcurrentHashMap<>();

    public TavilySearchService() {}

    public TavilySearchService(String apiKey, String apiUrl, boolean enabled, int timeoutMs) {
        this.apiKey = apiKey;
        this.apiUrl = apiUrl;
        this.enabled = enabled;
        this.timeoutMs = timeoutMs;
    }

    public void setCustomRestClient(RestClient customRestClient) {
        this.customRestClient = customRestClient;
    }

    public void setApiKey(String apiKey) {
        this.apiKey = apiKey;
    }

    public boolean isConfigured() {
        return enabled && apiKey != null && !apiKey.trim().isEmpty() && !apiKey.contains("your_");
    }

    public String getMaskedApiKey() {
        if (apiKey == null || apiKey.isBlank()) return "none";
        if (apiKey.length() <= 8) return "tvly-***";
        return apiKey.substring(0, 5) + "***" + apiKey.substring(apiKey.length() - 4);
    }

    /**
     * Executes real-time threat intelligence or scam query via Tavily Search API.
     *
     * @param query The search query or threat indicator
     * @param maxResults Maximum results to return (default 3)
     * @return Formatted JSON response containing answer and top search findings
     */
    public String search(String query, int maxResults) {
        if (!isConfigured()) {
            Map<String, Object> fallback = new LinkedHashMap<>();
            fallback.put("status", "unconfigured");
            fallback.put("message", "Live threat search is not enabled or Prahar-APIKEY is unconfigured.");
            try {
                return objectMapper.writeValueAsString(fallback);
            } catch (Exception e) {
                return "{\"status\":\"unconfigured\"}";
            }
        }

        if (query == null || query.isBlank()) {
            return "{\"status\":\"error\",\"message\":\"Search query cannot be empty.\"}";
        }

        String normalizedQuery = query.trim().toLowerCase();

        // Check in-memory cache
        CacheEntry cached = queryCache.get(normalizedQuery);
        if (cached != null && !cached.isExpired()) {
            log.debug("Tavily cache hit for query: '{}'", query);
            return cached.jsonResult;
        }

        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofMillis(timeoutMs));
        factory.setReadTimeout(Duration.ofMillis(timeoutMs));

        RestClient client = (this.customRestClient != null) ? this.customRestClient :
                RestClient.builder().requestFactory(factory).build();

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("api_key", apiKey.trim());
        payload.put("query", query.trim());
        payload.put("max_results", Math.max(1, Math.min(maxResults, 5)));
        payload.put("include_answer", true);

        try {
            String endpoint = (apiUrl != null && !apiUrl.isBlank()) ? apiUrl.trim() : "https://api.tavily.com/search";
            String responseBody = client.post()
                    .uri(endpoint)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(payload)
                    .retrieve()
                    .body(String.class);

            if (responseBody == null || responseBody.isBlank()) {
                return "{\"status\":\"no_results\",\"query\":\"" + sanitizeText(query) + "\"}";
            }

            JsonNode root = objectMapper.readTree(responseBody);
            Map<String, Object> parsed = new LinkedHashMap<>();
            parsed.put("status", "success");
            parsed.put("query", query.trim());

            String directAnswer = root.path("answer").asText(null);
            if (directAnswer != null && !directAnswer.isBlank()) {
                parsed.put("summaryAnswer", directAnswer.trim());
            }

            JsonNode resultsArray = root.path("results");
            List<Map<String, String>> findings = new ArrayList<>();
            if (resultsArray.isArray()) {
                for (JsonNode item : resultsArray) {
                    Map<String, String> f = new LinkedHashMap<>();
                    f.put("title", item.path("title").asText(""));
                    f.put("url", item.path("url").asText(""));
                    String content = item.path("content").asText("");
                    if (content.length() > 400) {
                        content = content.substring(0, 397) + "...";
                    }
                    f.put("snippet", content);
                    findings.add(f);
                }
            }
            parsed.put("findings", findings);

            String formattedJson = objectMapper.writeValueAsString(parsed);
            queryCache.put(normalizedQuery, new CacheEntry(formattedJson, Duration.ofMinutes(30)));
            return formattedJson;

        } catch (Exception e) {
            String safeError = sanitizeError(e.getMessage());
            log.warn("Tavily threat search failed for query '{}': {}", query, safeError);
            Map<String, Object> err = new LinkedHashMap<>();
            err.put("status", "search_error");
            err.put("error", safeError);
            try {
                return objectMapper.writeValueAsString(err);
            } catch (Exception ex) {
                return "{\"status\":\"search_error\"}";
            }
        }
    }

    private String sanitizeText(String text) {
        if (text == null) return "";
        return text.replace("\"", "'").replace("\n", " ");
    }

    public static String sanitizeError(String raw) {
        if (raw == null) return "Search provider error";
        return raw.replaceAll("(?i)(?:key|token|bearer|tvly)[ =:-]+([a-zA-Z0-9_\\-]{6,})", "[REDACTED_KEY]");
    }
}

