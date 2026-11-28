package com.phishshield.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.phishshield.dto.request.ChatMessageDto;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestClient;

import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.*;

/**
 * Dedicated Groq AI service communicating with Groq's official high-speed OpenAI-compatible API.
 * Uses Groq LPU inference with supported models (e.g., llama-3.3-70b-versatile).
 * Never exposes API keys or internal credentials to logs, clients, or test output.
 */
@Service
public class GroqService {

    private static final Logger log = LoggerFactory.getLogger(GroqService.class);

    public enum ProviderStatus {
        UNCONFIGURED,
        MISSING_CREDENTIALS,
        CONFIGURED_NOT_TESTED,
        PROVIDER_AVAILABLE,
        PROVIDER_ERROR
    }

    @Value("${app.ai.provider:groq}")
    private String configuredProvider;

    @Value("${app.ai.api-key:${GROQ_API_KEY:${AI_API_KEY:}}}")
    private String apiKey;

    @Value("${app.ai.model:${GROQ_MODEL:${AI_MODEL:llama-3.3-70b-versatile}}}")
    private String model;

    @Value("${app.ai.api-url:${GROQ_API_URL:${AI_API_URL:https://api.groq.com/openai/v1/chat/completions}}}")
    private String customApiUrl;

    @Value("${app.ai.timeout-ms:15000}")
    private int timeoutMs;

    @Value("${app.ai.fallback-enabled:true}")
    private boolean fallbackEnabled;

    @Value("${app.ai.enabled:${GROQ_ENABLED:true}}")
    private boolean groqEnabled;

    private volatile ProviderStatus status = ProviderStatus.CONFIGURED_NOT_TESTED;
    private volatile String lastErrorCategory = null;
    private volatile Long lastProbeTimestamp = null;
    private volatile boolean connectivityVerified = false;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private RestClient customRestClient;

    public interface ToolExecutor {
        String execute(String toolName, String argumentsJson);
    }

    public GroqService() {}

    public GroqService(String provider, String apiKey, String customApiUrl, String model, int timeoutMs) {
        this.configuredProvider = provider;
        this.apiKey = apiKey;
        this.customApiUrl = customApiUrl;
        this.model = model;
        this.timeoutMs = timeoutMs;
        this.groqEnabled = true;
    }

    public String getApiKey() { return apiKey; }
    public String getConfiguredProvider() { return configuredProvider; }
    public String getCustomApiUrl() { return customApiUrl; }
    public String getModel() { return model; }
    public int getTimeoutMs() { return timeoutMs; }

    public void setCustomRestClient(RestClient customRestClient) {
        this.customRestClient = customRestClient;
    }

    public void setConfiguration(String provider, String apiKey, String customApiUrl, String model, int timeoutMs) {
        this.configuredProvider = provider;
        this.apiKey = apiKey;
        this.customApiUrl = customApiUrl;
        this.model = model;
        this.timeoutMs = timeoutMs;
        this.status = ProviderStatus.CONFIGURED_NOT_TESTED;
        this.lastErrorCategory = null;
        this.connectivityVerified = false;
    }

    public boolean isConfigured() {
        boolean hasKey = apiKey != null && !apiKey.trim().isEmpty();
        String prov = resolveProviderName();
        return !"none".equalsIgnoreCase(prov) && hasKey && groqEnabled;
    }

    public boolean isFallbackEnabled() {
        return fallbackEnabled;
    }

    public String resolveProviderName() {
        String prov = (configuredProvider != null) ? configuredProvider.trim().toLowerCase() : "none";
        boolean hasKey = (apiKey != null && !apiKey.trim().isEmpty());
        if ("none".equals(prov) && hasKey) {
            return "groq";
        }
        return prov;
    }

    public String getResolvedModel() {
        if (model != null && !model.trim().isEmpty()) {
            return model.trim();
        }
        return "llama-3.3-70b-versatile";
    }

    /**
     * Resolves the target Groq API URL.
     * Uses official Groq chat completions endpoint by default, or custom URL if configured.
     */
    public String resolveApiEndpoint() {
        if (customApiUrl != null && !customApiUrl.trim().isEmpty()) {
            return customApiUrl.trim();
        }
        return "https://api.groq.com/openai/v1/chat/completions";
    }

    /**
     * Executes a chat completion generation request using the official Groq API.
     */
    public String generateChatCompletion(String systemInstruction,
                                         List<ChatMessageDto> conversationHistory,
                                         String userMessage,
                                         List<Map<String, Object>> tools,
                                         ToolExecutor toolExecutor,
                                         int maxTokens) throws Exception {
        if (!isConfigured()) {
            throw new IllegalStateException("Groq AI provider is not configured or missing API credentials.");
        }

        String endpoint = resolveApiEndpoint();
        String activeModel = getResolvedModel();

        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofMillis(timeoutMs));
        factory.setReadTimeout(Duration.ofMillis(timeoutMs));

        RestClient client = (this.customRestClient != null) ? this.customRestClient :
                RestClient.builder().requestFactory(factory).build();

        try {
            String result = executeGroqChatFlow(client, endpoint, activeModel, systemInstruction,
                    conversationHistory, userMessage, tools, toolExecutor, maxTokens);
            this.status = ProviderStatus.PROVIDER_AVAILABLE;
            this.lastErrorCategory = null;
            this.connectivityVerified = true;
            this.lastProbeTimestamp = System.currentTimeMillis();
            return result;
        } catch (HttpStatusCodeException e) {
            int code = e.getStatusCode().value();
            String responseBody = e.getResponseBodyAsString();
            boolean isModelNotFound = (code == 404) || (code == 400 && responseBody.contains("model_not_found"));

            // Automatic resilient fallback to accessible models on Groq
            if (isModelNotFound && !"openai/gpt-oss-120b".equals(activeModel)) {
                log.info("Groq model '{}' not found; automatically attempting fallback to 'openai/gpt-oss-120b'", activeModel);
                try {
                    String result = executeGroqChatFlow(client, endpoint, "openai/gpt-oss-120b", systemInstruction,
                            conversationHistory, userMessage, tools, toolExecutor, maxTokens);
                    this.status = ProviderStatus.PROVIDER_AVAILABLE;
                    this.lastErrorCategory = null;
                    this.connectivityVerified = true;
                    this.lastProbeTimestamp = System.currentTimeMillis();
                    return result;
                } catch (Exception ex2) {
                    log.info("Groq fallback to 'openai/gpt-oss-120b' failed; trying 'qwen/qwen3.8-27b'");
                    try {
                        String result = executeGroqChatFlow(client, endpoint, "qwen/qwen3.8-27b", systemInstruction,
                                conversationHistory, userMessage, tools, toolExecutor, maxTokens);
                        this.status = ProviderStatus.PROVIDER_AVAILABLE;
                        this.lastErrorCategory = null;
                        this.connectivityVerified = true;
                        this.lastProbeTimestamp = System.currentTimeMillis();
                        return result;
                    } catch (Exception ex3) {
                        log.warn("All Groq model fallbacks exhausted: {}", ex3.getMessage());
                    }
                }
            }

            String msg;
            if (code == 401 || code == 403) {
                msg = "Invalid or unauthorized API key for Groq (HTTP " + code + ")";
            } else if (code == 429) {
                msg = "Rate limit or quota exceeded for Groq (HTTP 429)";
            } else if (code == 404) {
                msg = "Specified model '" + activeModel + "' not accessible or deprecated on Groq (HTTP 404)";
            } else {
                msg = "Groq API returned HTTP " + code;
            }
            this.status = ProviderStatus.PROVIDER_ERROR;
            this.lastErrorCategory = sanitizeError(msg);
            this.connectivityVerified = false;
            this.lastProbeTimestamp = System.currentTimeMillis();
            throw new RuntimeException(msg);
        } catch (Exception e) {
            this.status = ProviderStatus.PROVIDER_ERROR;
            this.connectivityVerified = false;
            this.lastProbeTimestamp = System.currentTimeMillis();
            if (e.getCause() instanceof SocketTimeoutException || e instanceof SocketTimeoutException) {
                String msg = "Connection to Groq timed out after " + timeoutMs + "ms";
                this.lastErrorCategory = sanitizeError(msg);
                throw new RuntimeException(msg);
            }
            this.lastErrorCategory = sanitizeError(e.getMessage());
            throw e;
        }
    }

    /**
     * Executes multi-turn OpenAI-compatible chat flow with Groq, supporting function calling.
     */
    private String executeGroqChatFlow(RestClient client,
                                       String endpoint,
                                       String modelName,
                                       String systemInstruction,
                                       List<ChatMessageDto> history,
                                       String userMessage,
                                       List<Map<String, Object>> tools,
                                       ToolExecutor toolExecutor,
                                       int maxTokens) throws Exception {
        List<Map<String, Object>> messages = new ArrayList<>();

        // 1. System prompt
        if (systemInstruction != null && !systemInstruction.isBlank()) {
            messages.add(Map.of("role", "system", "content", systemInstruction));
        }

        // 2. Bounded conversation history (last 8 turns to preserve context within token budget)
        if (history != null && !history.isEmpty()) {
            int start = Math.max(0, history.size() - 8);
            for (int i = start; i < history.size(); i++) {
                ChatMessageDto turn = history.get(i);
                if (turn.getContent() != null && !turn.getContent().isBlank()) {
                    String role = "assistant".equalsIgnoreCase(turn.getRole()) ? "assistant" : "user";
                    messages.add(Map.of("role", role, "content", turn.getContent()));
                }
            }
        }

        // 3. Current user message
        messages.add(Map.of("role", "user", "content", userMessage));

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("model", modelName);
        payload.put("messages", messages);
        payload.put("max_tokens", Math.max(100, maxTokens));
        payload.put("temperature", 0.2);

        if (tools != null && !tools.isEmpty()) {
            payload.put("tools", tools);
        }

        String responseBody = client.post()
                .uri(endpoint)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey.trim())
                .contentType(MediaType.APPLICATION_JSON)
                .body(payload)
                .retrieve()
                .body(String.class);

        if (responseBody == null || responseBody.isBlank()) {
            throw new RuntimeException("Groq returned an empty response envelope.");
        }

        JsonNode root = objectMapper.readTree(responseBody);
        JsonNode choiceMsg = root.path("choices").path(0).path("message");
        JsonNode toolCallsNode = choiceMsg.path("tool_calls");

        // Tool execution flow
        if (toolCallsNode.isArray() && !toolCallsNode.isEmpty() && toolExecutor != null) {
            List<Map<String, Object>> toolCallList = new ArrayList<>();
            for (JsonNode tc : toolCallsNode) {
                Map<String, Object> tcMap = new LinkedHashMap<>();
                tcMap.put("id", tc.path("id").asText());
                tcMap.put("type", "function");
                tcMap.put("function", Map.of(
                        "name", tc.path("function").path("name").asText(),
                        "arguments", tc.path("function").path("arguments").asText()
                ));
                toolCallList.add(tcMap);
            }

            messages.add(Map.of("role", "assistant", "tool_calls", toolCallList));

            for (JsonNode tc : toolCallsNode) {
                String callId = tc.path("id").asText();
                String fnName = tc.path("function").path("name").asText();
                String argsJson = tc.path("function").path("arguments").asText();
                String toolResult = toolExecutor.execute(fnName, argsJson);

                Map<String, Object> toolMsg = new LinkedHashMap<>();
                toolMsg.put("role", "tool");
                toolMsg.put("tool_call_id", callId);
                toolMsg.put("name", fnName);
                toolMsg.put("content", toolResult != null ? toolResult : "{}");
                messages.add(toolMsg);
            }

            Map<String, Object> secondPayload = new LinkedHashMap<>();
            secondPayload.put("model", modelName);
            secondPayload.put("messages", messages);
            secondPayload.put("max_tokens", maxTokens);
            secondPayload.put("temperature", 0.2);

            String secondResp = client.post()
                    .uri(endpoint)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey.trim())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(secondPayload)
                    .retrieve()
                    .body(String.class);

            JsonNode secondRoot = objectMapper.readTree(secondResp);
            String synthesized = secondRoot.path("choices").path(0).path("message").path("content").asText();
            if (synthesized != null && !synthesized.isBlank()) {
                return synthesized.trim();
            }
        }

        String content = choiceMsg.path("content").asText();
        if (content == null || content.isBlank()) {
            String reasoning = choiceMsg.path("reasoning").asText();
            if (reasoning != null && !reasoning.isBlank()) {
                content = reasoning;
            }
        }
        if (content == null || content.isBlank()) {
            throw new RuntimeException("Groq returned a message with empty content.");
        }
        return content.trim();
    }

    /**
     * Executes an actual minimal generation request ("ping") to verify end-to-end connectivity.
     */
    public synchronized boolean probeConnectivity() {
        if (!isConfigured()) {
            this.status = ProviderStatus.UNCONFIGURED;
            this.connectivityVerified = false;
            return false;
        }

        try {
            generateChatCompletion("You are a connectivity test probe. Reply with PONG.",
                    Collections.emptyList(),
                    "ping",
                    Collections.emptyList(),
                    null,
                    10);
            this.status = ProviderStatus.PROVIDER_AVAILABLE;
            this.lastErrorCategory = null;
            this.connectivityVerified = true;
            this.lastProbeTimestamp = System.currentTimeMillis();
            return true;
        } catch (Exception e) {
            this.status = ProviderStatus.PROVIDER_ERROR;
            this.lastErrorCategory = sanitizeError(e.getMessage());
            this.connectivityVerified = false;
            this.lastProbeTimestamp = System.currentTimeMillis();
            return false;
        }
    }

    public Map<String, Object> getDiagnostics(boolean probe) {
        Map<String, Object> diag = new LinkedHashMap<>();
        String prov = resolveProviderName();
        boolean hasKey = (apiKey != null && !apiKey.trim().isEmpty());
        boolean isNone = "none".equalsIgnoreCase(prov);

        diag.put("provider", isNone ? "none" : prov);
        diag.put("configured", isConfigured());
        diag.put("hasApiKey", hasKey);
        diag.put("model", getResolvedModel());
        diag.put("endpoint", maskEndpoint(resolveApiEndpoint()));
        diag.put("timeoutMs", timeoutMs);
        diag.put("fallbackEnabled", fallbackEnabled);
        diag.put("activeMode", isConfigured() ? "GEN_AI_PROVIDER" : "RULE_BASED_SAFETY_ENGINE");

        if (isNone) {
            status = ProviderStatus.UNCONFIGURED;
            diag.put("status", ProviderStatus.UNCONFIGURED.name());
            diag.put("connectivityVerified", false);
            diag.put("configurationGuide", "To enable live Groq AI, set GROQ_API_KEY and GROQ_ENABLED=true in .env.");
        } else if (!hasKey) {
            status = ProviderStatus.MISSING_CREDENTIALS;
            diag.put("status", ProviderStatus.MISSING_CREDENTIALS.name());
            diag.put("connectivityVerified", false);
            diag.put("configurationGuide", "Provider '" + prov + "' selected, but GROQ_API_KEY is missing.");
        } else {
            if (probe) {
                probeConnectivity();
            }
            diag.put("status", status.name());
            diag.put("connectivityVerified", connectivityVerified);
            if (lastErrorCategory != null) {
                diag.put("lastError", lastErrorCategory);
                diag.put("lastErrorCategory", lastErrorCategory);
            }
            if (lastProbeTimestamp != null) {
                diag.put("lastCheckedTimestamp", lastProbeTimestamp);
            }
        }

        return diag;
    }

    private String maskEndpoint(String endpoint) {
        if (endpoint == null) return "none";
        return endpoint.replaceAll("key=[^&]+", "key=REDACTED");
    }

    public static String sanitizeError(String raw) {
        if (raw == null) return "Unknown provider error";
        String scrubbed = raw.replaceAll("(?i)(?:key|token|bearer|secret)[ =:]+([a-zA-Z0-9_\\-]{6,})", "[REDACTED]");
        if (scrubbed.length() > 200) {
            return scrubbed.substring(0, 197) + "...";
        }
        return scrubbed;
    }
}

