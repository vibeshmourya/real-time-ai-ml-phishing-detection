package com.phishshield.service.ai;

import com.phishshield.config.GroqConfig;
import com.phishshield.dto.ai.GroqChatRequest;
import com.phishshield.dto.ai.GroqChatResponse;
import com.phishshield.dto.request.ChatMessageDto;
import com.phishshield.exception.LLMProviderException;
import com.phishshield.exception.LLMProviderException.ErrorCategory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

/**
 * Primary Groq conversational AI service implementing {@link LLMProvider}.
 * Supports multi-turn context, configurable model/tokens/temperature, and tool calling.
 */
@Service
public class GroqChatService implements LLMProvider {

    private static final Logger log = LoggerFactory.getLogger(GroqChatService.class);
    private static final int MAX_HISTORY_TURNS = 8;
    private static final int MAX_HISTORY_CHARS = 2000;
    private static final int MAX_TOTAL_HISTORY_CHARS = 6000;
    private static final Pattern MODEL_CITATION_ARTIFACT_PATTERN = Pattern.compile(
            "\\s*(?:【[^】]*†[^】]*】|\\[\\d+†source\\])"
    );

    public enum ProviderStatus {
        UNCONFIGURED,
        MISSING_CREDENTIALS,
        CONFIGURED_NOT_TESTED,
        PROVIDER_AVAILABLE,
        PROVIDER_ERROR
    }

    private GroqConfig config;
    private final GroqClientService clientService;

    private volatile ProviderStatus status = ProviderStatus.CONFIGURED_NOT_TESTED;
    private volatile String lastErrorCategory = null;
    private volatile Long lastProbeTimestamp = null;
    private volatile boolean connectivityVerified = false;
    private volatile Long lastLatencyMs = null;
    private final AtomicLong totalRequests = new AtomicLong(0);
    private final AtomicLong totalLatencyMs = new AtomicLong(0);

    @Autowired
    public GroqChatService(GroqConfig config, GroqClientService clientService) {
        this.config = config != null ? config : new GroqConfig();
        this.clientService = clientService != null ? clientService : new GroqClientService();
    }

    public GroqChatService(GroqConfig config) {
        this(config, new GroqClientService());
    }

    public GroqConfig getConfig() {
        return config;
    }

    public void updateConfig(GroqConfig newConfig) {
        this.config = newConfig != null ? newConfig : new GroqConfig();
        this.status = ProviderStatus.CONFIGURED_NOT_TESTED;
        this.lastErrorCategory = null;
        this.connectivityVerified = false;
    }

    public void setCustomRestClient(RestClient customRestClient) {
        this.clientService.setCustomRestClient(customRestClient);
    }

    @Override
    public String getProviderName() {
        return "groq";
    }

    @Override
    public boolean isConfigured() {
        return config != null && config.isConfigured();
    }

    public String getResolvedModel() {
        return config != null ? config.resolveModel() : GroqConfig.DEFAULT_MODEL;
    }

    public String resolveApiEndpoint() {
        return config != null ? config.resolveChatCompletionsUrl() : GroqConfig.DEFAULT_BASE_URL + "/chat/completions";
    }

    @Override
    public String generateReply(String systemInstruction,
                                List<ChatMessageDto> conversationHistory,
                                String userMessage,
                                List<Map<String, Object>> tools,
                                ToolExecutor toolExecutor,
                                Integer maxTokensOverride) {
        if (!config.isEnabled()) {
            throw new LLMProviderException("groq", ErrorCategory.MISSING_CREDENTIALS,
                    "Groq AI provider is disabled via GROQ_ENABLED=false.");
        }
        if (!config.hasValidApiKey()) {
            this.status = ProviderStatus.MISSING_CREDENTIALS;
            throw new LLMProviderException("groq", ErrorCategory.MISSING_CREDENTIALS,
                    "Groq AI provider is missing GROQ_API_KEY credentials.");
        }

        String endpoint = resolveApiEndpoint();
        String primaryModel = getResolvedModel();
        int maxTokens = resolveEffectiveMaxTokens(maxTokensOverride);
        double temperature = config.getTemperature();
        int timeoutMs = config.getTimeoutMs();

        long startNs = System.nanoTime();
        try {
            String result = executeChatFlow(
                    endpoint, primaryModel, systemInstruction, conversationHistory,
                    userMessage, tools, toolExecutor, maxTokens, temperature, timeoutMs);
            long elapsedMs = Math.max(0L, (System.nanoTime() - startNs) / 1_000_000L);
            recordLatency(elapsedMs, primaryModel, conversationHistory != null ? conversationHistory.size() : 0);
            markAvailable();
            return result;
        } catch (LLMProviderException ex) {
            markError(ex.getMessage());
            throw ex;
        } catch (Exception ex) {
            String safe = LLMProviderException.sanitizeMessage(ex.getMessage());
            markError(safe);
            throw new LLMProviderException("groq", ErrorCategory.PROVIDER_ERROR, null, safe, ex);
        }
    }

    private String executeChatFlow(String endpoint,
                                   String modelName,
                                   String systemInstruction,
                                   List<ChatMessageDto> history,
                                   String userMessage,
                                   List<Map<String, Object>> tools,
                                   ToolExecutor toolExecutor,
                                   int maxTokens,
                                   double temperature,
                                   int timeoutMs) {
        List<Map<String, Object>> messages = buildMessageList(systemInstruction, history, userMessage);

        GroqChatRequest request = new GroqChatRequest(
                modelName, messages, maxTokens, temperature, tools,
                (tools != null && !tools.isEmpty()) ? "auto" : null);

        int retries = config != null ? config.getMaxRetries() : 0;
        GroqChatResponse response = clientService.sendChatCompletion(
                request, endpoint, config.getApiKey(), timeoutMs, retries);

        GroqChatResponse.Message choiceMsg = response.getFirstChoice().getMessage();

        if (choiceMsg.hasToolCalls() && toolExecutor != null) {
            appendAssistantToolCalls(messages, choiceMsg.getToolCalls());
            executeAndAppendToolResults(messages, choiceMsg.getToolCalls(), toolExecutor);

            GroqChatRequest synthesisRequest = new GroqChatRequest(
                    modelName, messages, maxTokens, temperature, null, null);
            GroqChatResponse secondResponse = clientService.sendChatCompletion(
                    synthesisRequest, endpoint, config.getApiKey(), timeoutMs, retries);
            choiceMsg = secondResponse.getFirstChoice().getMessage();
        }

        return extractNonEmptyContent(choiceMsg);
    }

    private List<Map<String, Object>> buildMessageList(String systemInstruction,
                                                       List<ChatMessageDto> history,
                                                       String userMessage) {
        List<Map<String, Object>> messages = new ArrayList<>();
        if (systemInstruction != null && !systemInstruction.isBlank()) {
            messages.add(Map.of("role", "system", "content", systemInstruction));
        }

        if (history != null && !history.isEmpty()) {
            int start = Math.max(0, history.size() - MAX_HISTORY_TURNS);
            List<Map<String, Object>> selectedHistory = new ArrayList<>();
            int remainingBudget = MAX_TOTAL_HISTORY_CHARS;

            // Prioritize the most recent turns within the total character budget
            for (int i = history.size() - 1; i >= start && remainingBudget >= 100; i--) {
                ChatMessageDto turn = history.get(i);
                if (turn != null && turn.getContent() != null && !turn.getContent().isBlank()) {
                    String role = "assistant".equalsIgnoreCase(turn.getRole()) ? "assistant" : "user";
                    String content = com.phishshield.util.SensitiveDataScrubber.scrub(turn.getContent());
                    int cap = Math.min(MAX_HISTORY_CHARS, remainingBudget);
                    if (content.length() > cap) {
                        content = content.substring(0, cap);
                    }
                    remainingBudget -= content.length();
                    selectedHistory.add(Map.of("role", role, "content", content));
                }
            }
            Collections.reverse(selectedHistory);
            messages.addAll(selectedHistory);
        }

        String safeUserMessage = com.phishshield.util.SensitiveDataScrubber.scrub(userMessage);
        messages.add(Map.of("role", "user", "content", safeUserMessage));
        return messages;
    }

    private void appendAssistantToolCalls(List<Map<String, Object>> messages,
                                        List<GroqChatResponse.ToolCall> toolCalls) {
        List<Map<String, Object>> serializedCalls = new ArrayList<>();
        for (GroqChatResponse.ToolCall tc : toolCalls) {
            String fnName = tc.getFunction() != null ? tc.getFunction().getName() : "";
            String fnArgs = tc.getFunction() != null && tc.getFunction().getArguments() != null
                    ? tc.getFunction().getArguments() : "{}";
            Map<String, Object> callMap = new LinkedHashMap<>();
            callMap.put("id", tc.getId());
            callMap.put("type", "function");
            callMap.put("function", Map.of("name", fnName, "arguments", fnArgs));
            serializedCalls.add(callMap);
        }
        messages.add(Map.of("role", "assistant", "tool_calls", serializedCalls));
    }

    private void executeAndAppendToolResults(List<Map<String, Object>> messages,
                                             List<GroqChatResponse.ToolCall> toolCalls,
                                             ToolExecutor toolExecutor) {
        for (GroqChatResponse.ToolCall tc : toolCalls) {
            String fnName = tc.getFunction() != null ? tc.getFunction().getName() : "";
            String argsJson = tc.getFunction() != null ? tc.getFunction().getArguments() : "{}";
            String toolResult = toolExecutor.execute(fnName, argsJson);

            Map<String, Object> toolMsg = new LinkedHashMap<>();
            toolMsg.put("role", "tool");
            toolMsg.put("tool_call_id", tc.getId());
            toolMsg.put("name", fnName);
            toolMsg.put("content", toolResult != null ? toolResult : "{}");
            messages.add(toolMsg);
        }
    }

    private String extractNonEmptyContent(GroqChatResponse.Message message) {
        if (message != null) {
            if (message.getContent() != null && !message.getContent().isBlank()) {
                String cleaned = cleanModelArtifacts(message.getContent());
                if (!cleaned.isBlank()) {
                    return cleaned;
                }
            }
            if (message.getReasoning() != null && !message.getReasoning().isBlank()) {
                String cleaned = cleanModelArtifacts(message.getReasoning());
                if (!cleaned.isBlank()) {
                    return cleaned;
                }
            }
        }
        throw new LLMProviderException("groq", ErrorCategory.EMPTY_RESPONSE,
                "Groq returned a response with empty message content.");
    }

    /**
     * Strips unsupported internal model source marker artifacts (such as 【4†source】 or [4†source])
     * while preserving legitimate Markdown links, retrieved URLs, and standard bracketed text.
     */
    public static String cleanModelArtifacts(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String cleaned = MODEL_CITATION_ARTIFACT_PATTERN.matcher(raw).replaceAll("");
        cleaned = cleaned.replace('\u202F', ' ').replace('\u00A0', ' ');
        return cleaned.trim();
    }

    private int resolveEffectiveMaxTokens(Integer maxTokensOverride) {
        int configuredMax = (config != null && config.getMaxTokens() > 0)
                ? config.getMaxTokens() : GroqConfig.DEFAULT_MAX_TOKENS;
        if (maxTokensOverride != null && maxTokensOverride > 0) {
            return Math.min(maxTokensOverride, configuredMax);
        }
        return configuredMax;
    }

    @Override
    public synchronized boolean probeConnectivity() {
        if (!isConfigured()) {
            this.status = config.hasValidApiKey() ? ProviderStatus.UNCONFIGURED : ProviderStatus.MISSING_CREDENTIALS;
            this.connectivityVerified = false;
            return false;
        }
        try {
            generateReply("You are a connectivity test probe. Reply with PONG.",
                    Collections.emptyList(), "ping", Collections.emptyList(), null, 16);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    public Map<String, Object> getDiagnostics(boolean probe) {
        Map<String, Object> diag = new LinkedHashMap<>();
        boolean hasKey = config != null && config.hasValidApiKey();
        boolean enabled = config != null && config.isEnabled();

        diag.put("provider", enabled ? "groq" : "none");
        diag.put("configured", isConfigured());
        diag.put("hasApiKey", hasKey);
        diag.put("model", getResolvedModel());
        diag.put("endpoint", maskEndpoint(resolveApiEndpoint()));
        diag.put("timeoutMs", config != null ? config.getTimeoutMs() : GroqConfig.DEFAULT_TIMEOUT_SECONDS * 1000);
        diag.put("maxTokens", config != null ? config.getMaxTokens() : GroqConfig.DEFAULT_MAX_TOKENS);
        diag.put("temperature", config != null ? config.getTemperature() : GroqConfig.DEFAULT_TEMPERATURE);
        diag.put("activeMode", isConfigured() ? "GEN_AI_PROVIDER" : "RULE_BASED_SAFETY_ENGINE");

        if (!enabled) {
            status = ProviderStatus.UNCONFIGURED;
            diag.put("status", ProviderStatus.UNCONFIGURED.name());
            diag.put("connectivityVerified", false);
            diag.put("configurationGuide", "Groq AI is disabled. Set GROQ_ENABLED=true and GROQ_API_KEY in .env.");
        } else if (!hasKey) {
            status = ProviderStatus.MISSING_CREDENTIALS;
            diag.put("status", ProviderStatus.MISSING_CREDENTIALS.name());
            diag.put("connectivityVerified", false);
            diag.put("configurationGuide", "Groq AI provider is selected, but GROQ_API_KEY is missing.");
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
        diag.put("totalRequests", totalRequests.get());
        if (lastLatencyMs != null) {
            diag.put("lastLatencyMs", lastLatencyMs);
            long count = totalRequests.get();
            diag.put("averageLatencyMs", count > 0 ? totalLatencyMs.get() / count : lastLatencyMs);
        }
        return diag;
    }

    private void recordLatency(long elapsedMs, String modelName, int historyCount) {
        this.lastLatencyMs = elapsedMs;
        this.totalRequests.incrementAndGet();
        this.totalLatencyMs.addAndGet(elapsedMs);
        log.info("[Groq Latency] model={} durationMs={} historyTurns={}", modelName, elapsedMs, historyCount);
    }

    private void markAvailable() {
        this.status = ProviderStatus.PROVIDER_AVAILABLE;
        this.lastErrorCategory = null;
        this.connectivityVerified = true;
        this.lastProbeTimestamp = System.currentTimeMillis();
    }

    private void markError(String sanitizedReason) {
        this.status = ProviderStatus.PROVIDER_ERROR;
        this.lastErrorCategory = LLMProviderException.sanitizeMessage(sanitizedReason);
        this.connectivityVerified = false;
        this.lastProbeTimestamp = System.currentTimeMillis();
    }

    private String maskEndpoint(String endpoint) {
        if (endpoint == null) return "none";
        return endpoint.replaceAll("key=[^&]+", "key=REDACTED");
    }
}
