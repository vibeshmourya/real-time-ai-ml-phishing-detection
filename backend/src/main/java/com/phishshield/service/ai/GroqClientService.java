package com.phishshield.service.ai;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.phishshield.dto.ai.GroqChatRequest;
import com.phishshield.dto.ai.GroqChatResponse;
import com.phishshield.exception.LLMProviderException;
import com.phishshield.exception.LLMProviderException.ErrorCategory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Low-level HTTP transport client for Groq's OpenAI-compatible Chat Completions API.
 * Uses pooled Spring RestClient instances with configurable timeouts, bounded transient retry, and strict error sanitization.
 */
@Service
public class GroqClientService {

    private static final String PROVIDER = "groq";
    private static final int MAX_RESPONSE_CHARS = 1_048_576;
    private static final int MAX_CLIENT_POOL_SIZE = 8;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final ConcurrentHashMap<Integer, RestClient> pooledClients = new ConcurrentHashMap<>();
    private RestClient customRestClient;

    public void setCustomRestClient(RestClient customRestClient) {
        this.customRestClient = customRestClient;
    }

    public GroqChatResponse sendChatCompletion(GroqChatRequest request,
                                               String endpoint,
                                               String apiKey,
                                               int timeoutMs) {
        return sendChatCompletion(request, endpoint, apiKey, timeoutMs, 0);
    }

    public GroqChatResponse sendChatCompletion(GroqChatRequest request,
                                               String endpoint,
                                               String apiKey,
                                               int timeoutMs,
                                               int maxTransientRetries) {
        if (apiKey == null || apiKey.trim().isEmpty()) {
            throw new LLMProviderException(PROVIDER, ErrorCategory.MISSING_CREDENTIALS,
                    "Groq API key is missing or unconfigured.");
        }

        int retries = Math.max(0, Math.min(2, maxTransientRetries));
        LLMProviderException lastFailure = null;
        for (int attempt = 0; attempt <= retries; attempt++) {
            try {
                return executeSingleRequest(request, endpoint, apiKey, timeoutMs);
            } catch (LLMProviderException ex) {
                lastFailure = ex;
                boolean retryable = isTransientRetryable(ex);
                if (!retryable || attempt >= retries) {
                    throw ex;
                }
                sleepBackoff(150L * (1L << attempt));
            }
        }
        throw lastFailure != null ? lastFailure : new LLMProviderException(
                PROVIDER, ErrorCategory.PROVIDER_ERROR, "Groq chat request failed.");
    }

    private GroqChatResponse executeSingleRequest(GroqChatRequest request,
                                                  String endpoint,
                                                  String apiKey,
                                                  int timeoutMs) {

        RestClient client = resolveRestClient(timeoutMs);

        try {
            String responseBody = client.post()
                    .uri(endpoint)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey.trim())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(request)
                    .retrieve()
                    .body(String.class);

            if (responseBody == null || responseBody.isBlank()) {
                throw new LLMProviderException(PROVIDER, ErrorCategory.EMPTY_RESPONSE,
                        "Groq returned an empty response body.");
            }
            if (responseBody.length() > MAX_RESPONSE_CHARS) {
                throw new LLMProviderException(PROVIDER, ErrorCategory.MALFORMED_RESPONSE,
                        "Groq response exceeded maximum allowed payload size.");
            }

            GroqChatResponse parsed = objectMapper.readValue(responseBody, GroqChatResponse.class);
            if (parsed == null || parsed.getChoices() == null || parsed.getChoices().isEmpty()
                    || parsed.getFirstChoice().getMessage() == null) {
                throw new LLMProviderException(PROVIDER, ErrorCategory.MALFORMED_RESPONSE,
                        "Groq returned a malformed response without choices or message.");
            }
            return parsed;

        } catch (LLMProviderException ex) {
            throw ex;
        } catch (JsonProcessingException ex) {
            throw new LLMProviderException(PROVIDER, ErrorCategory.MALFORMED_RESPONSE,
                    null, "Failed to parse JSON response from Groq.", ex);
        } catch (HttpStatusCodeException ex) {
            throw classifyHttpException(ex, request.getModel());
        } catch (ResourceAccessException ex) {
            if (isTimeoutCause(ex)) {
                throw new LLMProviderException(PROVIDER, ErrorCategory.TIMEOUT,
                        null, "Connection to Groq timed out after " + timeoutMs + "ms", ex);
            }
            throw new LLMProviderException(PROVIDER, ErrorCategory.NETWORK_ERROR,
                    null, "Network failure communicating with Groq: " + ex.getMessage(), ex);
        } catch (Exception ex) {
            if (isTimeoutCause(ex)) {
                throw new LLMProviderException(PROVIDER, ErrorCategory.TIMEOUT,
                        null, "Connection to Groq timed out after " + timeoutMs + "ms", ex);
            }
            throw new LLMProviderException(PROVIDER, ErrorCategory.PROVIDER_ERROR,
                    null, "Unexpected error calling Groq: " + ex.getMessage(), ex);
        }
    }

    private RestClient resolveRestClient(int timeoutMs) {
        if (this.customRestClient != null) {
            return this.customRestClient;
        }
        int effectiveTimeout = Math.max(1000, timeoutMs);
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

    private boolean isTransientRetryable(LLMProviderException ex) {
        if (ex.getCategory() == ErrorCategory.NETWORK_ERROR) {
            return true;
        }
        Integer code = ex.getHttpStatus();
        return code != null && (code == 502 || code == 503 || code == 504);
    }

    private void sleepBackoff(long delayMs) {
        try {
            Thread.sleep(delayMs);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
    }

    private LLMProviderException classifyHttpException(HttpStatusCodeException ex, String model) {
        int code = ex.getStatusCode().value();
        String body = ex.getResponseBodyAsString();
        if (code == 401 || code == 403) {
            return new LLMProviderException(PROVIDER, ErrorCategory.UNAUTHORIZED, code,
                    "Invalid or unauthorized API key for Groq (HTTP " + code + ")", ex);
        }
        if (code == 429) {
            return new LLMProviderException(PROVIDER, ErrorCategory.RATE_LIMITED, code,
                    "Rate limit or quota exceeded for Groq (HTTP 429)", ex);
        }
        if (code == 404 || (code == 400 && body != null && body.contains("model_not_found"))) {
            return new LLMProviderException(PROVIDER, ErrorCategory.MODEL_UNAVAILABLE, code,
                    "Specified model '" + model + "' not accessible or unsupported on Groq (HTTP " + code + ")", ex);
        }
        return new LLMProviderException(PROVIDER, ErrorCategory.PROVIDER_ERROR, code,
                "Groq API returned HTTP " + code, ex);
    }

    private boolean isTimeoutCause(Throwable ex) {
        Throwable curr = ex;
        while (curr != null) {
            if (curr instanceof SocketTimeoutException) {
                return true;
            }
            String msg = curr.getMessage();
            if (msg != null && msg.toLowerCase().contains("timed out")) {
                return true;
            }
            curr = curr.getCause();
        }
        return false;
    }
}
