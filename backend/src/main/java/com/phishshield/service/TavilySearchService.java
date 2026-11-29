package com.phishshield.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.phishshield.config.TavilyConfig;
import com.phishshield.dto.ai.TavilySearchRequest;
import com.phishshield.dto.ai.TavilySearchResponse;
import com.phishshield.dto.ai.WebCitation;
import com.phishshield.dto.ai.WebSearchResult;
import com.phishshield.dto.ai.WebSearchResult.Status;
import com.phishshield.nlp.NlpIntent;
import com.phishshield.service.ai.TavilyResultNormalizer;
import com.phishshield.service.ai.TavilySearchPlanner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.net.SocketTimeoutException;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Dedicated Tavily Web Search Service for live cybersecurity threat intelligence,
 * official RBI/NPCI/CERT-In advisories, and website verification.
 * Uses Bearer token authentication, bounded TTL caching, and strict source URL validation.
 */
@Service
public class TavilySearchService {

    private static final Logger log = LoggerFactory.getLogger(TavilySearchService.class);
    private static final int MAX_CACHE_ENTRIES = 200;
    private static final int MAX_RESPONSE_CHARS = 524_288;
    private static final int MAX_CLIENT_POOL_SIZE = 8;
    private static final Duration CACHE_TTL = Duration.ofMinutes(30);

    private TavilyConfig config;
    private final TavilyResultNormalizer normalizer;
    private final TavilySearchPlanner planner;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final ConcurrentHashMap<Integer, RestClient> pooledClients = new ConcurrentHashMap<>();
    private RestClient customRestClient;

    private static class CacheEntry {
        final WebSearchResult result;
        final Instant expiresAt;

        CacheEntry(WebSearchResult result, Duration ttl) {
            this.result = result;
            this.expiresAt = Instant.now().plus(ttl);
        }

        boolean isExpired() {
            return Instant.now().isAfter(expiresAt);
        }
    }

    private final Map<String, CacheEntry> queryCache = new ConcurrentHashMap<>();
    private volatile Status lastStatus = Status.UNCONFIGURED;
    private volatile String lastError = null;
    private volatile Long lastCheckedTimestamp = null;
    private volatile Long lastSearchLatencyMs = null;
    private final AtomicLong cacheHits = new AtomicLong(0);
    private final AtomicLong cacheMisses = new AtomicLong(0);

    @Autowired
    public TavilySearchService(TavilyConfig config,
                               TavilyResultNormalizer normalizer,
                               TavilySearchPlanner planner) {
        this.config = config != null ? config : new TavilyConfig();
        this.normalizer = normalizer != null ? normalizer : new TavilyResultNormalizer();
        this.planner = planner != null ? planner : new TavilySearchPlanner();
    }

    public TavilySearchService() {
        this(new TavilyConfig(), new TavilyResultNormalizer(), new TavilySearchPlanner());
    }

    public TavilySearchService(String apiKey, String apiUrl, boolean enabled, int timeoutMs) {
        int timeoutSeconds = Math.max(1, (int) Math.ceil(timeoutMs / 1000.0));
        this.config = new TavilyConfig(
                enabled, apiKey, apiUrl,
                TavilyConfig.DEFAULT_MAX_RESULTS, TavilyConfig.DEFAULT_SEARCH_DEPTH, timeoutSeconds
        );
        this.normalizer = new TavilyResultNormalizer();
        this.planner = new TavilySearchPlanner();
    }

    public void setCustomRestClient(RestClient customRestClient) {
        this.customRestClient = customRestClient;
    }

    public void setApiKey(String apiKey) {
        this.config.setApiKey(apiKey);
    }

    public TavilyConfig getConfig() {
        return config;
    }

    public boolean isConfigured() {
        return config != null && config.isConfigured();
    }

    public String getMaskedApiKey() {
        return config != null ? config.getMaskedApiKey() : "none";
    }

    public TavilySearchPlanner.SearchPlan planSearch(String userMessage, NlpIntent intent, boolean hasScanContext) {
        return planner.planSearch(userMessage, intent, hasScanContext);
    }

    /**
     * Executes a structured Tavily search returning normalized, validated citations.
     */
    public WebSearchResult searchStructured(String query, Integer maxResultsOverride, String topic) {
        if (!isConfigured()) {
            String msg = "Live web search is not enabled or TAVILY_API_KEY is unconfigured.";
            recordHealth(Status.UNCONFIGURED, msg);
            return new WebSearchResult(
                    Status.UNCONFIGURED, query, null, Collections.emptyList(),
                    msg, false
            );
        }

        if (query == null || query.isBlank()) {
            return new WebSearchResult(
                    Status.ERROR, "", null, Collections.emptyList(),
                    "Search query cannot be empty.", false
            );
        }

        String trimmedQuery = com.phishshield.util.SensitiveDataScrubber.scrub(query);
        int maxResults = config.resolveMaxResults(maxResultsOverride);
        String effectiveTopic = ("news".equalsIgnoreCase(topic)) ? "news" : "general";
        String cacheKey = buildCacheKey(trimmedQuery, maxResults, effectiveTopic);

        CacheEntry cached = queryCache.get(cacheKey);
        if (cached != null && !cached.isExpired()) {
            cacheHits.incrementAndGet();
            WebSearchResult r = cached.result;
            recordHealth(r.getStatus(), r.getErrorMessage());
            return new WebSearchResult(r.getStatus(), r.getQuery(), r.getSummaryAnswer(),
                    r.getCitations(), r.getErrorMessage(), true);
        }
        cacheMisses.incrementAndGet();

        TavilySearchRequest requestPayload = new TavilySearchRequest(
                trimmedQuery,
                config.resolveSearchDepth(),
                effectiveTopic,
                maxResults,
                true
        );

        RestClient client = resolveRestClient();
        long startNs = System.nanoTime();

        try {
            String responseBody = client.post()
                    .uri(config.resolveApiUrl())
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + config.getApiKey().trim())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(requestPayload)
                    .retrieve()
                    .body(String.class);

            if (responseBody == null || responseBody.isBlank()) {
                recordHealth(Status.EMPTY_RESULTS, null);
                return new WebSearchResult(Status.EMPTY_RESULTS, trimmedQuery, null,
                        Collections.emptyList(), null, false);
            }
            if (responseBody.length() > MAX_RESPONSE_CHARS) {
                log.warn("Tavily response exceeded max allowed size ({} chars)", responseBody.length());
                String sizeErr = "Web search response exceeded maximum allowed payload size.";
                recordHealth(Status.ERROR, sizeErr);
                return new WebSearchResult(Status.ERROR, trimmedQuery, null,
                        Collections.emptyList(), sizeErr, false);
            }

            TavilySearchResponse parsed = objectMapper.readValue(responseBody, TavilySearchResponse.class);
            List<WebCitation> citations = normalizer.normalize(parsed.getResults(), maxResults);
            String summaryAnswer = normalizer.sanitizeText(parsed.getAnswer(), 800);

            if (citations.isEmpty() && summaryAnswer.isBlank()) {
                recordHealth(Status.EMPTY_RESULTS, null);
                return new WebSearchResult(Status.EMPTY_RESULTS, trimmedQuery, null,
                        Collections.emptyList(), null, false);
            }

            WebSearchResult result = new WebSearchResult(
                    Status.SUCCESS,
                    trimmedQuery,
                    summaryAnswer.isBlank() ? null : summaryAnswer,
                    citations,
                    null,
                    false
            );
            long elapsedMs = Math.max(0L, (System.nanoTime() - startNs) / 1_000_000L);
            this.lastSearchLatencyMs = elapsedMs;
            log.info("[Tavily Latency] topic={} citations={} durationMs={}", effectiveTopic, citations.size(), elapsedMs);
            recordHealth(Status.SUCCESS, null);
            cacheResult(cacheKey, result);
            return result;

        } catch (JsonProcessingException ex) {
            log.warn("Tavily returned malformed JSON for query '{}'", trimmedQuery);
            String parseErr = "Malformed search response from Tavily.";
            recordHealth(Status.MALFORMED_RESPONSE, parseErr);
            return new WebSearchResult(Status.MALFORMED_RESPONSE, trimmedQuery, null,
                    Collections.emptyList(), parseErr, false);
        } catch (HttpStatusCodeException ex) {
            int code = ex.getStatusCode().value();
            Status errStatus;
            String msg;
            if (code == 401 || code == 403) {
                errStatus = Status.UNAUTHORIZED;
                msg = "Invalid or unauthorized Tavily API key (HTTP " + code + ")";
            } else if (code == 429) {
                errStatus = Status.RATE_LIMITED;
                msg = "Tavily search rate limit exceeded (HTTP 429)";
            } else {
                errStatus = Status.ERROR;
                msg = "Tavily search API returned HTTP " + code;
            }
            log.warn("Tavily search failed for query '{}': {}", trimmedQuery, msg);
            recordHealth(errStatus, msg);
            return new WebSearchResult(errStatus, trimmedQuery, null, Collections.emptyList(), msg, false);
        } catch (ResourceAccessException ex) {
            if (isTimeoutCause(ex)) {
                String msg = "Tavily search timed out after " + config.getTimeoutMs() + "ms";
                log.warn(msg);
                recordHealth(Status.TIMEOUT, msg);
                return new WebSearchResult(Status.TIMEOUT, trimmedQuery, null, Collections.emptyList(), msg, false);
            }
            String safeErr = sanitizeError(ex.getMessage());
            log.warn("Tavily network error for query '{}': {}", trimmedQuery, safeErr);
            recordHealth(Status.NETWORK_ERROR, safeErr);
            return new WebSearchResult(Status.NETWORK_ERROR, trimmedQuery, null, Collections.emptyList(), safeErr, false);
        } catch (Exception ex) {
            if (isTimeoutCause(ex)) {
                String msg = "Tavily search timed out after " + config.getTimeoutMs() + "ms";
                log.warn(msg);
                recordHealth(Status.TIMEOUT, msg);
                return new WebSearchResult(Status.TIMEOUT, trimmedQuery, null, Collections.emptyList(), msg, false);
            }
            String safeErr = sanitizeError(ex.getMessage());
            log.warn("Tavily search error for query '{}': {}", trimmedQuery, safeErr);
            recordHealth(Status.ERROR, safeErr);
            return new WebSearchResult(Status.ERROR, trimmedQuery, null, Collections.emptyList(), safeErr, false);
        }
    }

    /**
     * Returns safe non-secret diagnostic telemetry for health and /api/chat/status checks.
     */
    public Map<String, Object> getDiagnostics() {
        Map<String, Object> diag = new LinkedHashMap<>();
        boolean enabled = config != null && config.isEnabled();
        boolean hasKey = config != null && config.hasValidApiKey();
        boolean configured = isConfigured();

        String statusLabel;
        if (!configured) {
            statusLabel = "UNCONFIGURED";
        } else if (lastCheckedTimestamp == null) {
            statusLabel = "CONFIGURED_NOT_TESTED";
        } else if (lastStatus == Status.SUCCESS || lastStatus == Status.EMPTY_RESULTS) {
            statusLabel = "AVAILABLE";
        } else {
            statusLabel = lastStatus.name();
        }

        diag.put("enabled", enabled);
        diag.put("configured", configured);
        diag.put("hasApiKey", hasKey);
        diag.put("status", statusLabel);
        diag.put("maxResults", config != null ? config.resolveMaxResults(null) : TavilyConfig.DEFAULT_MAX_RESULTS);
        diag.put("searchDepth", config != null ? config.resolveSearchDepth() : TavilyConfig.DEFAULT_SEARCH_DEPTH);
        diag.put("timeoutMs", config != null ? config.getTimeoutMs() : TavilyConfig.DEFAULT_TIMEOUT_SECONDS * 1000);
        diag.put("cacheEntries", queryCache.size());
        diag.put("cacheHits", cacheHits.get());
        diag.put("cacheMisses", cacheMisses.get());
        if (lastSearchLatencyMs != null) {
            diag.put("lastLatencyMs", lastSearchLatencyMs);
        }
        if (lastError != null) {
            diag.put("lastError", lastError);
        }
        if (lastCheckedTimestamp != null) {
            diag.put("lastCheckedTimestamp", lastCheckedTimestamp);
        }
        return diag;
    }

    private void recordHealth(Status status, String error) {
        this.lastStatus = status != null ? status : Status.ERROR;
        this.lastError = (error != null && !error.isBlank()) ? sanitizeError(error) : null;
        this.lastCheckedTimestamp = System.currentTimeMillis();
    }

    /**
     * Legacy JSON string entrypoint for tool calls and backwards-compatible consumers.
     */
    public String search(String query, int maxResults) {
        WebSearchResult res = searchStructured(query, maxResults, "general");
        Map<String, Object> out = new LinkedHashMap<>();
        switch (res.getStatus()) {
            case SUCCESS -> {
                out.put("status", "success");
                out.put("query", res.getQuery());
                if (res.getSummaryAnswer() != null) {
                    out.put("summaryAnswer", res.getSummaryAnswer());
                }
                List<Map<String, String>> findings = new ArrayList<>();
                for (WebCitation c : res.getCitations()) {
                    Map<String, String> f = new LinkedHashMap<>();
                    f.put("title", c.getTitle());
                    f.put("domain", c.getDomain());
                    f.put("url", c.getUrl());
                    f.put("snippet", c.getSummary());
                    findings.add(f);
                }
                out.put("findings", findings);
            }
            case UNCONFIGURED -> {
                out.put("status", "unconfigured");
                out.put("message", res.getErrorMessage());
            }
            case EMPTY_RESULTS -> {
                out.put("status", "no_results");
                out.put("query", sanitizeText(res.getQuery()));
            }
            default -> {
                out.put("status", "search_error");
                out.put("error", sanitizeError(res.getErrorMessage()));
            }
        }
        try {
            return objectMapper.writeValueAsString(out);
        } catch (Exception e) {
            return "{\"status\":\"search_error\"}";
        }
    }

    public void clearCache() {
        queryCache.clear();
    }

    private String buildCacheKey(String trimmedQuery, int maxResults, String topic) {
        String normalized = trimmedQuery
                .toLowerCase(Locale.ROOT)
                .replaceAll("\\s+", " ")
                .replaceAll("[?!.,;:]+$", "")
                .trim();
        return normalized + "|" + maxResults + "|" + topic + "|" + config.resolveSearchDepth();
    }

    private RestClient resolveRestClient() {
        if (this.customRestClient != null) {
            return this.customRestClient;
        }
        int effectiveTimeout = Math.max(1000, config.getTimeoutMs());
        if (pooledClients.size() >= MAX_CLIENT_POOL_SIZE && !pooledClients.containsKey(effectiveTimeout)) {
            pooledClients.clear();
        }
        return pooledClients.computeIfAbsent(effectiveTimeout, t -> {
            SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
            factory.setConnectTimeout(Duration.ofMillis(t));
            factory.setReadTimeout(Duration.ofMillis(t));
            return RestClient.builder().requestFactory(factory).build();
        });
    }

    private void cacheResult(String key, WebSearchResult result) {
        if (queryCache.size() >= MAX_CACHE_ENTRIES) {
            queryCache.entrySet().removeIf(e -> e.getValue().isExpired());
            if (queryCache.size() >= MAX_CACHE_ENTRIES) {
                queryCache.clear();
            }
        }
        queryCache.put(key, new CacheEntry(result, CACHE_TTL));
    }

    private boolean isTimeoutCause(Throwable ex) {
        Throwable curr = ex;
        while (curr != null) {
            if (curr instanceof SocketTimeoutException) {
                return true;
            }
            String msg = curr.getMessage();
            if (msg != null && msg.toLowerCase(Locale.ROOT).contains("timed out")) {
                return true;
            }
            curr = curr.getCause();
        }
        return false;
    }

    private String sanitizeText(String text) {
        if (text == null) return "";
        return text.replace("\"", "'").replace("\n", " ");
    }

    public static String sanitizeError(String raw) {
        if (raw == null) return "Search provider error";
        return raw.replaceAll("(?i)(?:key|token|bearer|tvly)[ =:-]+([a-zA-Z0-9_\\-]{6,})", "[REDACTED_KEY]")
                  .replaceAll("tvly-[a-zA-Z0-9_\\-]{4,}", "[REDACTED_KEY]");
    }
}
