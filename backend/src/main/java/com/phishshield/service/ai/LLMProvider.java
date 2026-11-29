package com.phishshield.service.ai;

import com.phishshield.dto.request.ChatMessageDto;

import java.util.List;
import java.util.Map;

/**
 * Abstraction for conversational LLM providers integrated into Ask Prahar.
 */
public interface LLMProvider {

    @FunctionalInterface
    interface ToolExecutor {
        String execute(String toolName, String argumentsJson);
    }

    String getProviderName();

    boolean isConfigured();

    String generateReply(String systemInstruction,
                         List<ChatMessageDto> conversationHistory,
                         String userMessage,
                         List<Map<String, Object>> tools,
                         ToolExecutor toolExecutor,
                         Integer maxTokensOverride);

    boolean probeConnectivity();

    Map<String, Object> getDiagnostics(boolean probe);
}
