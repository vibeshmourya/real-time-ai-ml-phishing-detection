package com.phishshield;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.phishshield.config.GroqConfig;
import com.phishshield.dto.request.ChatMessageDto;
import com.phishshield.dto.request.ChatRequest;
import com.phishshield.dto.response.ChatResponse;
import com.phishshield.exception.LLMProviderException;
import com.phishshield.exception.LLMProviderException.ErrorCategory;
import com.phishshield.service.ChatService;
import com.phishshield.service.GroqService;
import com.phishshield.service.ai.GroqChatService;
import com.phishshield.service.ai.GroqClientService;
import com.phishshield.service.ai.LLMProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.ResourceAccessException;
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
                "https://api.groq.com/openai/v1", "llama-3.3-70b-versatile", 30000);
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

        LLMProviderException ex = assertThrows(LLMProviderException.class, () ->
                emptyService.generateChatCompletion("sys", Collections.emptyList(), "test", null, null, 100));
        assertEquals(ErrorCategory.MISSING_CREDENTIALS, ex.getCategory());
    }

    @Test
    @DisplayName("Groq 2: Configuration detection and model/URL resolution")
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
        assertEquals(1024, diag.get("maxTokens"));
        assertEquals(0.3, diag.get("temperature"));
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
                .andExpect(jsonPath("$.max_completion_tokens").value(200))
                .andExpect(jsonPath("$.temperature").value(0.3))
                .andExpect(jsonPath("$.messages[0].role").value("system"))
                .andExpect(jsonPath("$.messages[1].role").value("user"))
                .andExpect(jsonPath("$.messages[1].content").value("What is phishing?"))
                .andRespond(withSuccess(objectMapper.writeValueAsString(mockResponse), MediaType.APPLICATION_JSON));

        String result = groqService.generateChatCompletion(
                "You are Ask Prahar.",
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
                "You are Ask Prahar.",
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

        LLMProviderException ex = assertThrows(LLMProviderException.class, () ->
                groqService.generateChatCompletion("sys", Collections.emptyList(), "test", null, null, 100));

        assertEquals(ErrorCategory.UNAUTHORIZED, ex.getCategory());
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

        LLMProviderException ex = assertThrows(LLMProviderException.class, () ->
                groqService.generateChatCompletion("sys", Collections.emptyList(), "test", null, null, 100));

        assertEquals(ErrorCategory.RATE_LIMITED, ex.getCategory());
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

    @Test
    @DisplayName("Groq 9: Timeout handling throws typed TIMEOUT exception")
    void testGroqTimeoutHandling() {
        mockServer.expect(requestTo("https://api.groq.com/openai/v1/chat/completions"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(request -> {
                    throw new ResourceAccessException("I/O error", new SocketTimeoutException("Read timed out"));
                });

        LLMProviderException ex = assertThrows(LLMProviderException.class, () ->
                groqService.generateChatCompletion("sys", Collections.emptyList(), "test", null, null, 100));

        assertEquals(ErrorCategory.TIMEOUT, ex.getCategory());
        assertTrue(ex.getMessage().toLowerCase().contains("timed out"));
        assertFalse(ex.getMessage().contains("gsk_test"));
    }

    @Test
    @DisplayName("Groq 10: Malformed JSON and missing choices throw MALFORMED_RESPONSE")
    void testGroqMalformedResponseHandling() {
        mockServer.expect(requestTo("https://api.groq.com/openai/v1/chat/completions"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{not-valid-json", MediaType.APPLICATION_JSON));

        LLMProviderException ex1 = assertThrows(LLMProviderException.class, () ->
                groqService.generateChatCompletion("sys", Collections.emptyList(), "test", null, null, 100));
        assertEquals(ErrorCategory.MALFORMED_RESPONSE, ex1.getCategory());

        mockServer.reset();
        mockServer.expect(requestTo("https://api.groq.com/openai/v1/chat/completions"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{\"id\":\"123\",\"choices\":[]}", MediaType.APPLICATION_JSON));

        LLMProviderException ex2 = assertThrows(LLMProviderException.class, () ->
                groqService.generateChatCompletion("sys", Collections.emptyList(), "test", null, null, 100));
        assertEquals(ErrorCategory.MALFORMED_RESPONSE, ex2.getCategory());
    }

    @Test
    @DisplayName("Groq 11: Empty response body or blank assistant content throw EMPTY_RESPONSE")
    void testGroqEmptyResponseHandling() {
        mockServer.expect(requestTo("https://api.groq.com/openai/v1/chat/completions"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("", MediaType.APPLICATION_JSON));

        LLMProviderException ex1 = assertThrows(LLMProviderException.class, () ->
                groqService.generateChatCompletion("sys", Collections.emptyList(), "test", null, null, 100));
        assertEquals(ErrorCategory.EMPTY_RESPONSE, ex1.getCategory());

        mockServer.reset();
        mockServer.expect(requestTo("https://api.groq.com/openai/v1/chat/completions"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"   \"}}]}", MediaType.APPLICATION_JSON));

        LLMProviderException ex2 = assertThrows(LLMProviderException.class, () ->
                groqService.generateChatCompletion("sys", Collections.emptyList(), "test", null, null, 100));
        assertEquals(ErrorCategory.EMPTY_RESPONSE, ex2.getCategory());
    }

    @Test
    @DisplayName("Groq 12: Configurable GroqConfig model, baseUrl, temperature, maxTokens, and enabled flag")
    void testGroqConfigParametersAndDisabledState() {
        GroqConfig customCfg = new GroqConfig(
                true,
                "gsk_custom_key_123456",
                "llama-3.1-8b-instant",
                "https://api.groq.com/openai/v1/",
                20,
                512,
                0.4
        );
        GroqClientService clientSvc = new GroqClientService();
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        clientSvc.setCustomRestClient(builder.build());

        LLMProvider provider = new GroqChatService(customCfg, clientSvc);
        assertEquals("groq", provider.getProviderName());
        assertTrue(provider.isConfigured());
        assertEquals("https://api.groq.com/openai/v1/chat/completions", customCfg.resolveChatCompletionsUrl());
        assertEquals(20000, customCfg.getTimeoutMs());

        server.expect(requestTo("https://api.groq.com/openai/v1/chat/completions"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.model").value("llama-3.1-8b-instant"))
                .andExpect(jsonPath("$.max_completion_tokens").value(512))
                .andExpect(jsonPath("$.temperature").value(0.4))
                .andRespond(withSuccess("{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"Custom model reply\"}}]}", MediaType.APPLICATION_JSON));

        String reply = provider.generateReply("System prompt", Collections.emptyList(), "Hello", null, null, null);
        server.verify();
        assertEquals("Custom model reply", reply);

        GroqConfig disabledCfg = new GroqConfig(false, "gsk_custom_key_123456", "llama-3.1-8b-instant", null, 30, 1024, 0.3);
        LLMProvider disabledProvider = new GroqChatService(disabledCfg, clientSvc);
        assertFalse(disabledProvider.isConfigured());
        assertThrows(LLMProviderException.class, () ->
                disabledProvider.generateReply("sys", Collections.emptyList(), "hi", null, null, null));
    }

    @Test
    @DisplayName("Groq 13: ChatService routes arbitrary general/programming/unrelated queries through Groq (not restricted to 22 intents)")
    void testAllNormalQueriesRouteThroughGroq() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

        ChatService chatService = new ChatService(
                null, null, null, null,
                "groq",
                "gsk_test_routing_key_12345",
                "https://api.groq.com/openai/v1/chat/completions",
                "llama-3.3-70b-versatile",
                30000
        );
        chatService.setCustomRestClient(builder.build());

        server.expect(requestTo("https://api.groq.com/openai/v1/chat/completions"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.messages[0].role").value("system"))
                .andExpect(jsonPath("$.messages[1].role").value("user"))
                .andExpect(jsonPath("$.messages[1].content").value("Hi"))
                .andExpect(jsonPath("$.messages[2].role").value("user"))
                .andExpect(jsonPath("$.messages[2].content").value("Explain Java streams with an example"))
                .andRespond(withSuccess("{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"Java Streams provide a functional pipeline for processing collections.\"}}]}", MediaType.APPLICATION_JSON));

        ChatRequest req = new ChatRequest();
        req.setMessage("Explain Java streams with an example");
        req.setConversationHistory(List.of(new ChatMessageDto("user", "Hi")));

        ChatResponse resp = chatService.processChat(req);
        server.verify();
        assertTrue(resp.isLiveAi());
        assertEquals("groq", resp.getProvider());
        assertTrue(resp.getReply().contains("Java Streams"));
    }

    @Test
    @DisplayName("Groq 14: Legacy 'gemini' provider string never activates Gemini; artifact cleaner strips model source markers cleanly")
    void testGeminiProviderNeverActivated() {
        ChatService chatService = new ChatService(
                null, null, null, null,
                "gemini",
                "AIzaLegacyKeyThatMustNotRouteToGemini",
                "",
                "gemini-1.5-flash",
                15000
        );
        assertEquals("groq", chatService.resolveActiveProvider());
        assertNotEquals("gemini", chatService.resolveActiveProvider());
        assertEquals("openai/gpt-oss-20b", GroqConfig.DEFAULT_MODEL);

        String dirty = "CERT-In advisory CISG-2026-02 【4†source】 protects against phishing [12†source]. Visit [CERT-In](https://www.cert-in.org.in/) [Verified Note].";
        String cleaned = GroqChatService.cleanModelArtifacts(dirty);
        assertFalse(cleaned.contains("†source"));
        assertTrue(cleaned.contains("CISG-2026-02 protects against phishing."));
        assertTrue(cleaned.contains("[CERT-In](https://www.cert-in.org.in/)"));
        assertTrue(cleaned.contains("[Verified Note]"));
    }

    @Test
    @DisplayName("Groq 15: DotEnvEnvironmentPostProcessor parses .env safely and skips test profile")
    void testDotEnvParsingAndTestProfileSkip() throws Exception {
        java.nio.file.Path tempEnv = java.nio.file.Files.createTempFile("prahar-dotenv-test", ".env");
        try {
            java.nio.file.Files.writeString(tempEnv,
                    "# Comment line\n" +
                    "GROQ_API_KEY=\"gsk_quoted_dummy_key_123\"\n" +
                    "export GROQ_MODEL='openai/gpt-oss-20b'\n" +
                    "TAVILY_API_KEY=tvly-plain_dummy_123\n");
            Map<String, Object> parsed = com.phishshield.config.DotEnvEnvironmentPostProcessor.parseDotEnv(tempEnv);
            assertEquals("gsk_quoted_dummy_key_123", parsed.get("GROQ_API_KEY"));
            assertEquals("openai/gpt-oss-20b", parsed.get("GROQ_MODEL"));
            assertEquals("tvly-plain_dummy_123", parsed.get("TAVILY_API_KEY"));
        } finally {
            java.nio.file.Files.deleteIfExists(tempEnv);
        }

        org.springframework.mock.env.MockEnvironment mockEnv = new org.springframework.mock.env.MockEnvironment();
        mockEnv.setActiveProfiles("test");
        new com.phishshield.config.DotEnvEnvironmentPostProcessor().postProcessEnvironment(mockEnv, null);
        assertFalse(mockEnv.getPropertySources().contains("praharDotEnvProperties"));
    }
}
