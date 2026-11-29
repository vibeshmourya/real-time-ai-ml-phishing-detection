package com.phishshield;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.phishshield.dto.request.ChatRequest;
import com.phishshield.dto.response.ChatResponse;
import com.phishshield.exception.LLMProviderException;
import com.phishshield.repository.URLScanRepository;
import com.phishshield.repository.UserRepository;
import com.phishshield.service.*;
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

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

@SpringBootTest
@ActiveProfiles("test")
class ProviderFallbackManagerTest {

    @Autowired
    private URLScanRepository urlScanRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private TransactionService transactionService;

    @Autowired
    private FraudIncidentService fraudIncidentService;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private ChatService buildService(String groqKey,
                                   MockRestServiceServer[] groqOut,
                                   String tavilyKey,
                                   boolean tavilyEnabled,
                                   MockRestServiceServer[] tavilyOut) {
        RestClient.Builder groqBuilder = RestClient.builder();
        groqOut[0] = MockRestServiceServer.bindTo(groqBuilder).build();

        ChatService service = new ChatService(
                urlScanRepository,
                userRepository,
                transactionService,
                fraudIncidentService,
                "groq",
                groqKey,
                "https://api.groq.com/openai/v1/chat/completions",
                "llama-3.3-70b-versatile",
                15000
        );
        service.setCustomRestClient(groqBuilder.build());

        RestClient.Builder tavilyBuilder = RestClient.builder();
        tavilyOut[0] = MockRestServiceServer.bindTo(tavilyBuilder).build();
        TavilySearchService tavily = new TavilySearchService(
                tavilyKey,
                "https://api.tavily.com/search",
                tavilyEnabled,
                10000
        );
        tavily.setCustomRestClient(tavilyBuilder.build());
        service.setTavilySearchService(tavily);
        return service;
    }

    @Test
    @DisplayName("FB-01: Scenario 1 — Tavily fails (429 rate limit) while Groq succeeds smoothly")
    void testScenario1TavilyFailsGroqSucceeds() throws Exception {
        MockRestServiceServer[] groqServer = new MockRestServiceServer[1];
        MockRestServiceServer[] tavilyServer = new MockRestServiceServer[1];
        ChatService service = buildService("gsk_fb_test_key_1", groqServer, "tvly-fb-test-1", true, tavilyServer);

        tavilyServer[0].expect(requestTo("https://api.tavily.com/search"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS).body("{\"detail\":\"rate limit\"}"));

        groqServer[0].expect(requestTo("https://api.groq.com/openai/v1/chat/completions"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess(objectMapper.writeValueAsString(Map.of(
                        "choices", List.of(Map.of("message", Map.of(
                                "role", "assistant",
                                "content", "Beware of fake banking APK scams distributed over messaging apps."
                        )))
                )), MediaType.APPLICATION_JSON));

        ChatRequest req = new ChatRequest();
        req.setMessage("What are the latest RBI cyber security warnings?");
        ChatResponse resp = service.processChat(req);

        tavilyServer[0].verify();
        groqServer[0].verify();

        assertTrue(resp.isLiveAi());
        assertEquals("groq", resp.getProvider());
        assertEquals(Boolean.FALSE, resp.getFallbackUsed());
        assertEquals(Boolean.FALSE, resp.getWebSearchUsed());
        assertNotNull(resp.getSearchNotice());
        assertTrue(resp.getSearchNotice().contains("rate limit"));

        Map<String, Object> diag = service.getAiProviderStatus(false);
        assertEquals("DEGRADED_WEB_SEARCH_UNAVAILABLE", diag.get("overallHealth"));
        assertEquals(Boolean.TRUE, diag.get("degradedMode"));
        @SuppressWarnings("unchecked")
        Map<String, Object> tavilyDiag = (Map<String, Object>) diag.get("tavily");
        assertEquals("RATE_LIMITED", tavilyDiag.get("status"));
    }

    @Test
    @DisplayName("FB-02: Scenario 2 — Groq fails (503) after Tavily retrieves verified sources; web findings preserved in fallback")
    void testScenario2GroqFailsTavilyFindingsPreserved() throws Exception {
        MockRestServiceServer[] groqServer = new MockRestServiceServer[1];
        MockRestServiceServer[] tavilyServer = new MockRestServiceServer[1];
        ChatService service = buildService("gsk_fb_test_key_2", groqServer, "tvly-fb-test-2", true, tavilyServer);

        Map<String, Object> tavilyBody = Map.of(
                "answer", "CERT-In advises users not to install unverified APKs.",
                "results", List.of(Map.of(
                        "title", "CERT-In APK Scam Advisory",
                        "url", "https://www.cert-in.org.in/advisory-apk",
                        "content", "Official warning against fake banking APK downloads.",
                        "score", 0.94
                ))
        );
        tavilyServer[0].expect(requestTo("https://api.tavily.com/search"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess(objectMapper.writeValueAsString(tavilyBody), MediaType.APPLICATION_JSON));

        groqServer[0].expect(requestTo("https://api.groq.com/openai/v1/chat/completions"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE).body("{\"error\":\"overloaded\"}"));

        ChatRequest req = new ChatRequest();
        req.setMessage("Latest CERT-In warnings on banking APK phishing");
        ChatResponse resp = service.processChat(req);

        tavilyServer[0].verify();
        groqServer[0].verify();

        assertFalse(resp.isLiveAi());
        assertEquals("groq_fallback", resp.getProvider());
        assertEquals(Boolean.TRUE, resp.getFallbackUsed());
        assertEquals(Boolean.TRUE, resp.getWebSearchUsed());
        assertEquals(1, resp.getSourcesCount());
        assertNotNull(resp.getCitations());
        assertEquals("https://www.cert-in.org.in/advisory-apk", resp.getCitations().get(0).getUrl());
        assertTrue(resp.getReply().contains("Verified Web Sources (Tavily Live Search)"));
        assertTrue(resp.getReply().contains("https://www.cert-in.org.in/advisory-apk"));
        assertNotNull(resp.getFallbackReason());
    }

    @Test
    @DisplayName("FB-03: Scenario 3 — Both Groq and Tavily fail cleanly into Prahar NLP guidance without secret leaks")
    void testScenario3BothProvidersFail() {
        MockRestServiceServer[] groqServer = new MockRestServiceServer[1];
        MockRestServiceServer[] tavilyServer = new MockRestServiceServer[1];
        ChatService service = buildService("gsk_secret_fb_key_3", groqServer, "tvly-secret-fb-3", true, tavilyServer);

        tavilyServer[0].expect(requestTo("https://api.tavily.com/search"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatus.BAD_GATEWAY).body("Upstream failure tvly-secret-fb-3"));

        groqServer[0].expect(requestTo("https://api.groq.com/openai/v1/chat/completions"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS).body("{\"error\":{\"message\":\"Daily quota exceeded gsk_secret_fb_key_3\"}}"));

        ChatRequest req = new ChatRequest();
        req.setMessage("What is the latest UPI fraud scam today and what should I do if money is stolen?");
        ChatResponse resp = service.processChat(req);

        tavilyServer[0].verify();
        groqServer[0].verify();

        assertFalse(resp.isLiveAi());
        assertEquals("groq_fallback", resp.getProvider());
        assertEquals(Boolean.TRUE, resp.getFallbackUsed());
        assertEquals(Boolean.FALSE, resp.getWebSearchUsed());
        assertEquals(0, resp.getSourcesCount());
        assertNotNull(resp.getSearchNotice());
        assertNotNull(resp.getFallbackReason());
        assertTrue(resp.getFallbackReason().contains("rate limit or daily quota"));
        assertFalse(resp.getReply().contains("gsk_secret_fb_key_3"));
        assertFalse(resp.getReply().contains("tvly-secret-fb-3"));
        assertFalse(resp.getReply().contains("Exception"));

        Map<String, Object> diag = service.getAiProviderStatus(false);
        assertEquals("PROVIDER_ERROR", diag.get("status"));
        assertEquals("FALLBACK_NLP_ONLY", diag.get("overallHealth"));
        assertEquals(Boolean.TRUE, diag.get("degradedMode"));
    }

    @Test
    @DisplayName("FB-04: Disabling fallback throws sanitized LLMProviderException; unconfigured Groq still uses Tavily when available")
    void testFallbackToggleAndUnconfiguredTavilyRescue() throws Exception {
        // Part A: aiFallbackEnabled = false rethrows sanitized LLMProviderException
        MockRestServiceServer[] groqServer = new MockRestServiceServer[1];
        MockRestServiceServer[] tavilyServer = new MockRestServiceServer[1];
        ChatService noFallback = buildService("gsk_secret_nofb_4", groqServer, "", false, tavilyServer);
        noFallback.setAiFallbackEnabled(false);

        groqServer[0].expect(requestTo("https://api.groq.com/openai/v1/chat/completions"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED).body("Invalid gsk_secret_nofb_4"));

        ChatRequest req = new ChatRequest();
        req.setMessage("Explain phishing");

        LLMProviderException thrown = assertThrows(LLMProviderException.class, () -> noFallback.processChat(req));
        assertFalse(thrown.getMessage().contains("gsk_secret_nofb_4"));
        groqServer[0].verify();

        // Part B: Groq missing key + Tavily configured retrieves live web citations into unconfigured fallback
        MockRestServiceServer[] groqServer2 = new MockRestServiceServer[1];
        MockRestServiceServer[] tavilyServer2 = new MockRestServiceServer[1];
        ChatService unconfiguredGroq = buildService("", groqServer2, "tvly-rescue-key-4", true, tavilyServer2);

        Map<String, Object> tavilyBody = Map.of(
                "answer", "NPCI UPI safety rules.",
                "results", List.of(Map.of(
                        "title", "NPCI UPI Safety Guidelines",
                        "url", "https://www.npci.org.in/what-we-do/upi/safety",
                        "content", "Never enter UPI PIN to receive money.",
                        "score", 0.96
                ))
        );
        tavilyServer2[0].expect(requestTo("https://api.tavily.com/search"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess(objectMapper.writeValueAsString(tavilyBody), MediaType.APPLICATION_JSON));

        ChatRequest webReq = new ChatRequest();
        webReq.setMessage("Latest NPCI UPI safety guidelines news");
        ChatResponse unconfResp = unconfiguredGroq.processChat(webReq);

        tavilyServer2[0].verify();
        assertEquals("groq_unconfigured", unconfResp.getProvider());
        assertEquals(Boolean.TRUE, unconfResp.getFallbackUsed());
        assertEquals(Boolean.TRUE, unconfResp.getWebSearchUsed());
        assertEquals(1, unconfResp.getSourcesCount());
        assertTrue(unconfResp.getReply().contains("https://www.npci.org.in/what-we-do/upi/safety"));

        Map<String, Object> diag2 = unconfiguredGroq.getAiProviderStatus(false);
        assertEquals("DEGRADED_LLM_UNAVAILABLE", diag2.get("overallHealth"));
    }
}
