package com.phishshield;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.phishshield.config.GroqConfig;
import com.phishshield.dto.ai.GroqChatRequest;
import com.phishshield.dto.ai.GroqChatResponse;
import com.phishshield.dto.ai.WebSearchResult;
import com.phishshield.dto.request.ChatMessageDto;
import com.phishshield.dto.request.ChatRequest;
import com.phishshield.dto.response.ChatResponse;
import com.phishshield.repository.URLScanRepository;
import com.phishshield.repository.UserRepository;
import com.phishshield.service.*;
import com.phishshield.service.ai.GroqChatService;
import com.phishshield.service.ai.GroqClientService;
import com.phishshield.service.ai.PraharToolExecutor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

@SpringBootTest
@ActiveProfiles("test")
class AskPraharPerformanceTest {

    @Autowired
    private URLScanRepository urlScanRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private TransactionService transactionService;

    @Autowired
    private FraudIncidentService fraudIncidentService;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    @DisplayName("PERF-01: Tavily normalized cache hits avoid duplicate HTTP calls and track cache telemetry")
    void testTavilyNormalizedCacheHitsAndTelemetry() throws Exception {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

        TavilySearchService tavily = new TavilySearchService(
                "tvly-perf-key-1", "https://api.tavily.com/search", true, 10000);
        tavily.setCustomRestClient(builder.build());

        Map<String, Object> body = Map.of(
                "answer", "Official advisory summary.",
                "results", List.of(Map.of(
                        "title", "CERT-In Security Alert",
                        "url", "https://www.cert-in.org.in/alert1",
                        "content", "Avoid fake banking apps.",
                        "score", 0.91
                ))
        );

        // Expect ONLY 1 actual HTTP POST even across 3 whitespace/punctuation/casing variants
        server.expect(requestTo("https://api.tavily.com/search"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess(objectMapper.writeValueAsString(body), MediaType.APPLICATION_JSON));

        WebSearchResult r1 = tavily.searchStructured("Latest CERT-In warnings?", 5, "general");
        WebSearchResult r2 = tavily.searchStructured("  latest   cert-in warnings  ", 5, "general");
        WebSearchResult r3 = tavily.searchStructured("latest cert-in warnings!!", 5, "general");

        server.verify();
        assertFalse(r1.isCached());
        assertTrue(r2.isCached());
        assertTrue(r3.isCached());
        assertEquals(1, r3.getCitations().size());

        Map<String, Object> diag = tavily.getDiagnostics();
        assertEquals(1L, diag.get("cacheMisses"));
        assertEquals(2L, diag.get("cacheHits"));
        assertNotNull(diag.get("lastLatencyMs"));
    }

    @Test
    @DisplayName("PERF-02: Same-turn tool search deduplication skips redundant Tavily HTTP call after pre-search")
    void testSameTurnTavilySearchDeduplication() throws Exception {
        RestClient.Builder groqBuilder = RestClient.builder();
        MockRestServiceServer groqServer = MockRestServiceServer.bindTo(groqBuilder).build();

        RestClient.Builder tavilyBuilder = RestClient.builder();
        MockRestServiceServer tavilyServer = MockRestServiceServer.bindTo(tavilyBuilder).build();

        ChatService chatService = new ChatService(
                urlScanRepository, userRepository, transactionService, fraudIncidentService,
                "groq", "gsk_perf_key_2", "https://api.groq.com/openai/v1/chat/completions", "llama-3.3-70b-versatile", 15000);
        chatService.setCustomRestClient(groqBuilder.build());

        TavilySearchService tavily = new TavilySearchService(
                "tvly-perf-key-2", "https://api.tavily.com/search", true, 10000);
        tavily.setCustomRestClient(tavilyBuilder.build());
        chatService.setTavilySearchService(tavily);

        Map<String, Object> tavilyBody = Map.of(
                "answer", "RBI advisory warning.",
                "results", List.of(Map.of(
                        "title", "RBI Alert",
                        "url", "https://www.rbi.org.in/alert-2026",
                        "content", "Never share OTP.",
                        "score", 0.95
                ))
        );

        // Pre-search runs once; subsequent tool call for same query must NOT hit Tavily HTTP again
        tavilyServer.expect(requestTo("https://api.tavily.com/search"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess(objectMapper.writeValueAsString(tavilyBody), MediaType.APPLICATION_JSON));

        String step1ToolCall = objectMapper.writeValueAsString(Map.of(
                "choices", List.of(Map.of("message", Map.of(
                        "role", "assistant",
                        "tool_calls", List.of(Map.of(
                                "id", "call_dedup_1",
                                "type", "function",
                                "function", Map.of("name", "search_threat_intelligence", "arguments",
                                        "{\"query\":\"Latest RBI cyber warnings\"}")
                        ))
                )))
        ));
        String step2Final = objectMapper.writeValueAsString(Map.of(
                "choices", List.of(Map.of("message", Map.of(
                        "role", "assistant",
                        "content", "RBI advises never sharing OTPs [rbi.org.in]."
                )))
        ));

        groqServer.expect(requestTo("https://api.groq.com/openai/v1/chat/completions"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess(step1ToolCall, MediaType.APPLICATION_JSON));
        groqServer.expect(requestTo("https://api.groq.com/openai/v1/chat/completions"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.messages[3].role").value("tool"))
                .andExpect(jsonPath("$.messages[3].content", containsString("rbi.org.in")))
                .andRespond(withSuccess(step2Final, MediaType.APPLICATION_JSON));

        ChatRequest req = new ChatRequest();
        req.setMessage("Latest RBI cyber warnings");
        ChatResponse resp = chatService.processChat(req);

        tavilyServer.verify();
        groqServer.verify();
        assertTrue(resp.isLiveAi());
        assertEquals(Boolean.TRUE, resp.getWebSearchUsed());
    }

    @Test
    @DisplayName("PERF-03: Conversation history budget prioritizes newest turns and bounds total payload")
    void testHistoryBudgetPrioritizesRecentTurns() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

        GroqConfig cfg = new GroqConfig(
                true, "gsk_perf_key_3", "llama-3.3-70b-versatile",
                "https://api.groq.com/openai/v1", 30, 512, 0.3);
        GroqChatService groqChat = new GroqChatService(cfg);
        groqChat.setCustomRestClient(builder.build());

        List<ChatMessageDto> verboseHistory = new ArrayList<>();
        verboseHistory.add(new ChatMessageDto("user", "OLDEST_TURN_MARKER " + "X".repeat(1980)));
        verboseHistory.add(new ChatMessageDto("assistant", "Y".repeat(2000)));
        verboseHistory.add(new ChatMessageDto("user", "Z".repeat(2000)));
        verboseHistory.add(new ChatMessageDto("assistant", "LATEST_CONTEXT_MARKER " + "W".repeat(1980)));

        server.expect(requestTo("https://api.groq.com/openai/v1/chat/completions"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().string(containsString("LATEST_CONTEXT_MARKER")))
                .andExpect(content().string(not(containsString("OLDEST_TURN_MARKER"))))
                .andRespond(withSuccess("{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"Bounded reply\"}}]}",
                        MediaType.APPLICATION_JSON));

        String reply = groqChat.generateReply("System prompt", verboseHistory, "Current question", Collections.emptyList(), null, null);
        server.verify();
        assertEquals("Bounded reply", reply);

        Map<String, Object> diag = groqChat.getDiagnostics(false);
        assertEquals(1L, diag.get("totalRequests"));
        assertNotNull(diag.get("lastLatencyMs"));
    }

    @Test
    @DisplayName("PERF-04: Transient 503 retry with bounded backoff succeeds when maxRetries > 0; tool search budget caps at 2")
    void testTransientRetryAndToolSearchBudget() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

        GroqClientService clientService = new GroqClientService();
        clientService.setCustomRestClient(builder.build());

        server.expect(requestTo("https://api.groq.com/openai/v1/chat/completions"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE).body("temporary overload"));
        server.expect(requestTo("https://api.groq.com/openai/v1/chat/completions"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"Recovered after retry\"}}]}",
                        MediaType.APPLICATION_JSON));

        GroqChatResponse resp = clientService.sendChatCompletion(
                new GroqChatRequest("llama-3.3-70b-versatile", Collections.<Map<String, Object>>emptyList(), 128, 0.3, null, null),
                "https://api.groq.com/openai/v1/chat/completions",
                "gsk_perf_key_4",
                5000,
                1
        );
        server.verify();
        assertEquals("Recovered after retry", resp.getFirstChoice().getMessage().getContent());

        // Verify per-turn tool search cap (max 2 live Tavily tool executions per turn)
        RestClient.Builder tavilyBuilder = RestClient.builder();
        MockRestServiceServer tavilyServer = MockRestServiceServer.bindTo(tavilyBuilder).build();
        tavilyServer.expect(requestTo("https://api.tavily.com/search"))
                .andRespond(withSuccess("{\"answer\":\"One\",\"results\":[]}", MediaType.APPLICATION_JSON));
        tavilyServer.expect(requestTo("https://api.tavily.com/search"))
                .andRespond(withSuccess("{\"answer\":\"Two\",\"results\":[]}", MediaType.APPLICATION_JSON));

        TavilySearchService tavily = new TavilySearchService("tvly-budget-key", "https://api.tavily.com/search", true, 5000);
        tavily.setCustomRestClient(tavilyBuilder.build());
        PraharToolExecutor executor = new PraharToolExecutor(null, null, null, null, null, null, tavily);
        PraharToolExecutor.ToolExecutionContext ctx = new PraharToolExecutor.ToolExecutionContext(1L);

        executor.executeTool("search_threat_intelligence", "{\"query\":\"query one\"}", ctx);
        executor.executeTool("search_threat_intelligence", "{\"query\":\"query two\"}", ctx);
        String capped = executor.executeTool("search_threat_intelligence", "{\"query\":\"query three\"}", ctx);

        tavilyServer.verify();
        assertTrue(capped.contains("search_budget_reached"));
    }
}
