package com.phishshield.dto.ai;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;
import java.util.Map;

/**
 * Request payload DTO conforming to Groq's OpenAI-compatible /chat/completions specification.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public class GroqChatRequest {

    private String model;
    private List<Map<String, Object>> messages;

    @JsonProperty("max_completion_tokens")
    private Integer maxCompletionTokens;

    private Double temperature;
    private List<Map<String, Object>> tools;

    @JsonProperty("tool_choice")
    private Object toolChoice;

    public GroqChatRequest() {}

    public GroqChatRequest(String model,
                           List<Map<String, Object>> messages,
                           Integer maxCompletionTokens,
                           Double temperature,
                           List<Map<String, Object>> tools,
                           Object toolChoice) {
        this.model = model;
        this.messages = messages;
        this.maxCompletionTokens = maxCompletionTokens;
        this.temperature = temperature;
        this.tools = (tools != null && !tools.isEmpty()) ? tools : null;
        this.toolChoice = (tools != null && !tools.isEmpty()) ? (toolChoice != null ? toolChoice : "auto") : null;
    }

    public String getModel() { return model; }
    public void setModel(String model) { this.model = model; }

    public List<Map<String, Object>> getMessages() { return messages; }
    public void setMessages(List<Map<String, Object>> messages) { this.messages = messages; }

    public Integer getMaxCompletionTokens() { return maxCompletionTokens; }
    public void setMaxCompletionTokens(Integer maxCompletionTokens) { this.maxCompletionTokens = maxCompletionTokens; }

    public Double getTemperature() { return temperature; }
    public void setTemperature(Double temperature) { this.temperature = temperature; }

    public List<Map<String, Object>> getTools() { return tools; }
    public void setTools(List<Map<String, Object>> tools) { this.tools = tools; }

    public Object getToolChoice() { return toolChoice; }
    public void setToolChoice(Object toolChoice) { this.toolChoice = toolChoice; }
}
