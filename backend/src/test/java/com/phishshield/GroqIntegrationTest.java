package com.phishshield;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.phishshield.dto.request.ChatMessageDto;
import com.phishshield.service.GroqService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.net.SocketTimeoutException;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class GroqIntegrationTest {

    private GroqService groqService;
    private RestClient.Builder restClientBuilder;
    private MockRestServiceServer mockServer;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeEach
    void setUp() {
        groqService = new GroqService("groq", "gsk_test_mock_groq_api_key_1234567890", 
                "https://api.groq.com/openai/v1/chat/completions", "llama-3.3-70b-versatile", 5000);
        restClientBuilder = RestClient.builder();
        mockServer = MockRestServiceServer.bindTo(restClientBuilder).build();
        groqService.setCustomRestClient(restClientBuilder.build());
    }

    @Test
    @DisplayName("Groq 1: Unconfigured service when API key is missing or empty")
    void testGroqServiceUnconfiguredWhenNoKey() {
        GroqService emptyService = new GroqService("groq", "", null, null, 5000);
        assertFalse(emptyService.isConfigured());
        Map<String, Object> diag = emptyService.getDiagnostics(false);
        assertEquals("MISSING_CREDENTIALS", diag.get("status"));
        assertFalse((Boolean) diag.get("configured"));
        assertFalse((Boolean) diag.get("hasApiKey"));

        assertThrows(IllegalStateException.class, () -> 
            emptyService.generateChatCompletion("sys", Collections.emptyList(), "test", null, null, 100));
    }

    @Test
    @DisplayName("Groq 2: Configuration detection and model resolution")
    void testGroqConfigurationAndDefaults() {
        assertTrue(groqService.isConfigured());
        assertEquals("groq", groqService.resolveProviderName());
        assertEquals("llama-3.3-70b-versatile", groqService.getResolvedModel());
        assertEquals("https://api.groq.com/openai/v1/chat/completions", groqService.resolveApiEndpoint());

        Map<String, Object> diag = groqService.getDiagnostics(false);
        assertEquals("groq", diag.get("provider"));
        assertTrue((Boolean) diag.get("configured"));
        assertTrue((Boolean) diag.get("hasApiKey"));
        assertEquals("llama-3.3-70b-versatile", diag.get("model"));
        assertFalse(diag.get("endpoint").toString().contains("gsk_test"));
    }

    @Test
    @DisplayName("Groq 3: Successful chat completion via Groq OpenAI-compatible API")
    void testGroqSuccessfulChatCompletion() throws Exception {
        Map<String, Object> messageContent = Map.of(
                "role", "assistant",
                "content", "Phishing is a social engineering attack where attackers impersonate trusted entities."
        );
        Map<String, Object> choice = Map.of(
                "index", 0,
                "message", messageContent,
                "finish_reason", "stop"
        );
        Map<String, Object> mockResponse = Map.of(
                "id", "chatcmpl-mock-groq-001",
                "object", "chat.completion",
                "created", 1700000000,
                "model", "llama-3.3-70b-versatile",
                "choices", List.of(choice)
        );

        mockServer.expect(requestTo("https://api.groq.com/openai/v1/chat/completions"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer gsk_test_mock_groq_api_key_1234567890"))
                .andExpect(header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE))
                .andExpect(jsonPath("$.model").value("llama-3.3-70b-versatile"))
                .andExpect(jsonPath("$.messages[0].role").value("system"))
                .andExpect(jsonPath("$.messages[1].role").value("user"))
                .andExpect(jsonPath("$.messages[1].content").value("What is phishing?"))
                .andRespond(withSuccess(objectMapper.writeValueAsString(mockResponse), MediaType.APPLICATION_JSON));

        String result = groqService.generateChatCompletion(
                "You are Prahar AI Assistant.",
                Collections.emptyList(),
                "What is phishing?",
                null,
                null,
                200
        );

        mockServer.verify();
        assertNotNull(result);
        assertTrue(result.contains("Phishing is a social engineering attack"));
    }

    @Test
    @DisplayName("Groq 4: Tool execution flow (analyze_url) and synthesis")
    void testGroqToolCallingExecution() throws Exception {
        // Step 1: Groq returns tool_call for analyze_url
        Map<String, Object> toolCall = Map.of(
                "id", "call_abc123",
                "type", "function",
                "function", Map.of(
                        "name", "analyze_url",
                        "arguments", "{\"url\":\"http://fake-sbi-login.top\"}"
                )
        );
        Map<String, Object> choice1 = Map.of(
                "index", 0,
                "message", Map.of(
                        "role", "assistant",
                        "tool_calls", List.of(toolCall)
                )
        );
        Map<String, Object> step1Response = Map.of(
                "id", "chatcmpl-step1",
                "model", "llama-3.3-70b-versatile",
                "choices", List.of(choice1)
        );

        // Step 2: Groq receives tool execution output and synthesizes final answer
        Map<String, Object> choice2 = Map.of(
                "index", 0,
                "message", Map.of(
                        "role", "assistant",
                        "content", "Prahar analyzed http://fake-sbi-login.top and flagged it as DANGEROUS phishing (Risk: 92/100)."
                )
        );
        Map<String, Object> step2Response = Map.of(
                "id", "chatcmpl-step2",
                "model", "llama-3.3-70b-versatile",
                "choices", List.of(choice2)
        );

        mockServer.expect(requestTo("https://api.groq.com/openai/v1/chat/completions"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess(objectMapper.writeValueAsString(step1Response), MediaType.APPLICATION_JSON));

        mockServer.expect(requestTo("https://api.groq.com/openai/v1/chat/completions"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.messages[2].role").value("assistant"))
                .andExpect(jsonPath("$.messages[3].role").value("tool"))
                .andExpect(jsonPath("$.messages[3].tool_call_id").value("call_abc123"))
                .andRespond(withSuccess(objectMapper.writeValueAsString(step2Response), MediaType.APPLICATION_JSON));

        List<Map<String, Object>> tools = List.of(Map.of("type", "function", "function", Map.of("name", "analyze_url")));

        String synthesized = groqService.generateChatCompletion(
                "You are Prahar AI.",
                Collections.emptyList(),
                "Analyze http://fake-sbi-login.top",
                tools,
                (fn, args) -> "{\"riskScore\":92,\"riskLevel\":\"DANGEROUS\",\"verdict\":\"PHISHING\"}",
                300
        );

        mockServer.verify();
        assertNotNull(synthesized);
        assertTrue(synthesized.contains("DANGEROUS phishing"));
    }

    @Test
    @DisplayName("Groq 5: HTTP 401 Unauthorized handling without leaking credentials")
    void testGroqHttp401Unauthorized() {
        mockServer.expect(requestTo("https://api.groq.com/openai/v1/chat/completions"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED).body("{\"error\":{\"message\":\"Invalid API Key\"}}"));

        Exception ex = assertThrows(RuntimeException.class, () ->
                groqService.generateChatCompletion("sys", Collections.emptyList(), "test", null, null, 100));

        assertTrue(ex.getMessage().contains("401"));
        assertFalse(ex.getMessage().contains("gsk_test"));
        Map<String, Object> diag = groqService.getDiagnostics(false);
        assertEquals("PROVIDER_ERROR", diag.get("status"));
    }

    @Test
    @DisplayName("Groq 6: HTTP 429 Rate limit exceeded handling")
    void testGroqHttp429RateLimit() {
        mockServer.expect(requestTo("https://api.groq.com/openai/v1/chat/completions"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS).body("{\"error\":{\"message\":\"Rate limit exceeded\"}}"));

        Exception ex = assertThrows(RuntimeException.class, () ->
                groqService.generateChatCompletion("sys", Collections.emptyList(), "test", null, null, 100));

        assertTrue(ex.getMessage().contains("429") || ex.getMessage().contains("Rate limit"));
        Map<String, Object> diag = groqService.getDiagnostics(false);
        assertEquals("PROVIDER_ERROR", diag.get("status"));
    }

    @Test
    @DisplayName("Groq 7: Probe connectivity verification")
    void testGroqProbeConnectivity() throws Exception {
        Map<String, Object> pongMsg = Map.of("role", "assistant", "content", "PONG");
        Map<String, Object> choice = Map.of("index", 0, "message", pongMsg);
        Map<String, Object> pongResp = Map.of("choices", List.of(choice));

        mockServer.expect(requestTo("https://api.groq.com/openai/v1/chat/completions"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess(objectMapper.writeValueAsString(pongResp), MediaType.APPLICATION_JSON));

        boolean ok = groqService.probeConnectivity();
        mockServer.verify();
        assertTrue(ok);

        Map<String, Object> diag = groqService.getDiagnostics(false);
        assertEquals("PROVIDER_AVAILABLE", diag.get("status"));
        assertTrue((Boolean) diag.get("connectivityVerified"));
    }

    @Test
    @DisplayName("Groq 8: Error sanitization redacts sensitive tokens")
    void testErrorSanitization() {
        String leaked = "Error from API: bearer gsk_abc123secretToken456 failed";
        String clean = GroqService.sanitizeError(leaked);
        assertFalse(clean.contains("gsk_abc123secretToken456"));
        assertTrue(clean.contains("[REDACTED]"));
    }
}
