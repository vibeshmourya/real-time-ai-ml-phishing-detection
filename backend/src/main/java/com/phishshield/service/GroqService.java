package com.phishshield.service;

import com.phishshield.config.GroqConfig;
import com.phishshield.dto.request.ChatMessageDto;
import com.phishshield.exception.LLMProviderException;
import com.phishshield.service.ai.GroqChatService;
import com.phishshield.service.ai.LLMProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Map;

/**
 * Facade service delegating to {@link GroqChatService} while maintaining backwards-compatible
 * constructor and method signatures for existing callers and tests.
 */
@Service
public class GroqService implements LLMProvider {

    public enum ProviderStatus {
        UNCONFIGURED,
        MISSING_CREDENTIALS,
        CONFIGURED_NOT_TESTED,
        PROVIDER_AVAILABLE,
        PROVIDER_ERROR
    }

    public interface ToolExecutor {
        String execute(String toolName, String argumentsJson);
    }

    private String configuredProvider = "groq";
    private String apiKey = "";
    private String model = GroqConfig.DEFAULT_MODEL;
    private String customApiUrl = GroqConfig.DEFAULT_BASE_URL;
    private int timeoutMs = GroqConfig.DEFAULT_TIMEOUT_SECONDS * 1000;
    private boolean groqEnabled = true;

    private final GroqChatService groqChatService;

    @Autowired
    public GroqService(GroqChatService groqChatService) {
        this.groqChatService = groqChatService;
        if (groqChatService != null && groqChatService.getConfig() != null) {
            GroqConfig cfg = groqChatService.getConfig();
            this.apiKey = cfg.getApiKey();
            this.model = cfg.resolveModel();
            this.customApiUrl = cfg.getBaseUrl();
            this.timeoutMs = cfg.getTimeoutMs();
            this.groqEnabled = cfg.isEnabled();
        }
    }

    public GroqService() {
        this(new GroqChatService(new GroqConfig()));
    }

    public GroqService(String provider, String apiKey, String customApiUrl, String model, int timeoutMs) {
        this.configuredProvider = provider != null ? provider : "groq";
        this.apiKey = apiKey != null ? apiKey : "";
        this.customApiUrl = customApiUrl;
        this.model = (model != null && !model.isBlank()) ? model : GroqConfig.DEFAULT_MODEL;
        this.timeoutMs = timeoutMs > 0 ? timeoutMs : GroqConfig.DEFAULT_TIMEOUT_SECONDS * 1000;
        this.groqEnabled = !"none".equalsIgnoreCase(this.configuredProvider);
        this.groqChatService = new GroqChatService(buildConfig());
    }

    private GroqConfig buildConfig() {
        int timeoutSeconds = Math.max(1, (int) Math.ceil(timeoutMs / 1000.0));
        return new GroqConfig(
                groqEnabled,
                apiKey,
                model,
                customApiUrl,
                timeoutSeconds,
                GroqConfig.DEFAULT_MAX_TOKENS,
                GroqConfig.DEFAULT_TEMPERATURE
        );
    }

    public String getApiKey() { return apiKey; }
    public String getConfiguredProvider() { return configuredProvider; }
    public String getCustomApiUrl() { return customApiUrl; }
    public String getModel() { return model; }
    public int getTimeoutMs() { return timeoutMs; }

    public void setCustomRestClient(RestClient customRestClient) {
        this.groqChatService.setCustomRestClient(customRestClient);
    }

    public void setConfiguration(String provider, String apiKey, String customApiUrl, String model, int timeoutMs) {
        this.configuredProvider = provider != null ? provider : "groq";
        this.apiKey = apiKey != null ? apiKey : "";
        this.customApiUrl = customApiUrl;
        this.model = (model != null && !model.isBlank()) ? model : GroqConfig.DEFAULT_MODEL;
        this.timeoutMs = timeoutMs > 0 ? timeoutMs : GroqConfig.DEFAULT_TIMEOUT_SECONDS * 1000;
        this.groqEnabled = !"none".equalsIgnoreCase(this.configuredProvider) || !this.apiKey.isBlank();
        this.groqChatService.updateConfig(buildConfig());
    }

    @Override
    public String getProviderName() {
        return "groq";
    }

    @Override
    public boolean isConfigured() {
        String prov = resolveProviderName();
        return !"none".equalsIgnoreCase(prov) && groqChatService.isConfigured();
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
        return groqChatService.getResolvedModel();
    }

    public String resolveApiEndpoint() {
        return groqChatService.resolveApiEndpoint();
    }

    public String generateChatCompletion(String systemInstruction,
                                         List<ChatMessageDto> conversationHistory,
                                         String userMessage,
                                         List<Map<String, Object>> tools,
                                         ToolExecutor toolExecutor,
                                         int maxTokens) {
        LLMProvider.ToolExecutor adapted = toolExecutor != null ? toolExecutor::execute : null;
        return generateReply(systemInstruction, conversationHistory, userMessage, tools, adapted, maxTokens);
    }

    @Override
    public String generateReply(String systemInstruction,
                                List<ChatMessageDto> conversationHistory,
                                String userMessage,
                                List<Map<String, Object>> tools,
                                LLMProvider.ToolExecutor toolExecutor,
                                Integer maxTokensOverride) {
        return groqChatService.generateReply(
                systemInstruction, conversationHistory, userMessage, tools, toolExecutor, maxTokensOverride);
    }

    @Override
    public synchronized boolean probeConnectivity() {
        return groqChatService.probeConnectivity();
    }

    @Override
    public Map<String, Object> getDiagnostics(boolean probe) {
        Map<String, Object> diag = groqChatService.getDiagnostics(probe);
        if ("none".equalsIgnoreCase(resolveProviderName())) {
            diag.put("provider", "none");
            diag.put("configured", false);
            diag.put("status", ProviderStatus.UNCONFIGURED.name());
            diag.put("activeMode", "RULE_BASED_SAFETY_ENGINE");
            diag.put("configurationGuide", "To enable live Groq AI, set GROQ_API_KEY and GROQ_ENABLED=true in .env.");
        }
        return diag;
    }

    public static String sanitizeError(String raw) {
        return LLMProviderException.sanitizeMessage(raw);
    }
}
