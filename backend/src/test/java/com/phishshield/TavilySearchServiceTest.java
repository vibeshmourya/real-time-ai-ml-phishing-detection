package com.phishshield;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.phishshield.config.TavilyConfig;
import com.phishshield.dto.ai.TavilySearchResponse;
import com.phishshield.dto.ai.WebCitation;
import com.phishshield.dto.ai.WebSearchResult;
import com.phishshield.dto.request.ChatRequest;
import com.phishshield.dto.response.ChatResponse;
import com.phishshield.nlp.NlpIntent;
import com.phishshield.service.ChatService;
import com.phishshield.service.TavilySearchService;
import com.phishshield.service.ai.TavilyResultNormalizer;
import com.phishshield.service.ai.TavilySearchPlanner;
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
import java.util.List;
import java.util.Map;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class TavilySearchServiceTest {

    private TavilySearchService tavilySearchService;
    private RestClient.Builder restClientBuilder;
    private MockRestServiceServer mockServer;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeEach
    void setUp() {
        tavilySearchService = new TavilySearchService("tvly-mock-key-1234567890", "https://api.tavily.com/search", true, 15000);
        restClientBuilder = RestClient.builder();
        mockServer = MockRestServiceServer.bindTo(restClientBuilder).build();
        tavilySearchService.setCustomRestClient(restClientBuilder.build());
    }

    @Test
    @DisplayName("Tavily 1: Configuration check, defaults, and key masking")
    void testConfigurationAndMasking() {
        assertTrue(tavilySearchService.isConfigured());
        String masked = tavilySearchService.getMaskedApiKey();
        assertTrue(masked.startsWith("tvly-"));
        assertTrue(masked.contains("***"));
        assertFalse(masked.contains("1234567890"));

        TavilySearchService empty = new TavilySearchService("", "https://api.tavily.com/search", true, 5000);
        assertFalse(empty.isConfigured());
        assertEquals(WebSearchResult.Status.UNCONFIGURED, empty.searchStructured("test", null, "general").getStatus());

        TavilyConfig cfg = new TavilyConfig(true, "tvly-abc12345", null, 5, "advanced", 15);
        assertEquals("https://api.tavily.com/search", cfg.resolveApiUrl());
        assertEquals("advanced", cfg.resolveSearchDepth());
        assertEquals(5, cfg.resolveMaxResults(null));
        assertEquals(15000, cfg.getTimeoutMs());
    }

    @Test
    @DisplayName("Tavily 2: Successful search uses Bearer auth and returns structured findings & citations")
    void testSuccessfulSearch() throws Exception {
        Map<String, Object> mockResult = Map.of(
                "title", "SBI Fake KYC Alert",
                "url", "https://cybercrime.gov.in/advisories/sbi-alert",
                "content", "Fraudsters are circulating fake APK links claiming SBI KYC updates.",
                "score", 0.92
        );
        Map<String, Object> mockTavilyResp = Map.of(
                "answer", "The domain sbi-kyc.top is a known phishing domain targeting SBI customers.",
                "query", "is sbi-kyc.top a scam",
                "results", List.of(mockResult)
        );

        mockServer.expect(requestTo("https://api.tavily.com/search"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer tvly-mock-key-1234567890"))
                .andExpect(jsonPath("$.query").value("is sbi-kyc.top a scam"))
                .andExpect(jsonPath("$.search_depth").value("basic"))
                .andExpect(jsonPath("$.max_results").value(2))
                .andExpect(jsonPath("$.include_answer").value(true))
                .andRespond(withSuccess(objectMapper.writeValueAsString(mockTavilyResp), MediaType.APPLICATION_JSON));

        String json = tavilySearchService.search("is sbi-kyc.top a scam", 2);
        mockServer.verify();

        assertNotNull(json);
        assertTrue(json.contains("sbi-kyc.top is a known phishing domain"));
        assertTrue(json.contains("SBI Fake KYC Alert"));
        assertTrue(json.contains("cybercrime.gov.in"));
    }

    @Test
    @DisplayName("Tavily 3: Unauthorized (401) error handling without leaking secrets")
    void testErrorHandling() {
        mockServer.expect(requestTo("https://api.tavily.com/search"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED).body("{\"detail\": \"Unauthorized tvly-mock-key-1234567890\"}"));

        String result = tavilySearchService.search("test query", 2);
        assertNotNull(result);
        assertTrue(result.contains("search_error"));
        assertFalse(result.contains("1234567890"));
    }

    @Test
    @DisplayName("Tavily 4: Empty results handling returns EMPTY_RESULTS")
    void testEmptyResults() {
        mockServer.expect(requestTo("https://api.tavily.com/search"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{\"query\":\"obscure query\",\"answer\":\"\",\"results\":[]}", MediaType.APPLICATION_JSON));

        WebSearchResult res = tavilySearchService.searchStructured("obscure query", 5, "general");
        mockServer.verify();
        assertEquals(WebSearchResult.Status.EMPTY_RESULTS, res.getStatus());
        assertTrue(res.getCitations().isEmpty());
        assertFalse(res.isSuccessWithFindings());
    }

    @Test
    @DisplayName("Tavily 5: Rate limit (HTTP 429) handling")
    void testRateLimit429() {
        mockServer.expect(requestTo("https://api.tavily.com/search"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS).body("{\"detail\":\"Rate limit exceeded\"}"));

        WebSearchResult res = tavilySearchService.searchStructured("latest threats", 5, "news");
        mockServer.verify();
        assertEquals(WebSearchResult.Status.RATE_LIMITED, res.getStatus());
        assertTrue(res.getErrorMessage().contains("429"));
    }

    @Test
    @DisplayName("Tavily 6: Timeout handling returns TIMEOUT without throwing")
    void testTimeoutHandling() {
        mockServer.expect(requestTo("https://api.tavily.com/search"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(req -> {
                    throw new ResourceAccessException("I/O error", new SocketTimeoutException("Read timed out"));
                });

        WebSearchResult res = tavilySearchService.searchStructured("latest rbi guidelines", 5, "general");
        mockServer.verify();
        assertEquals(WebSearchResult.Status.TIMEOUT, res.getStatus());
        assertTrue(res.getErrorMessage().toLowerCase().contains("timed out"));
    }

    @Test
    @DisplayName("Tavily 7: Malformed JSON response returns MALFORMED_RESPONSE")
    void testMalformedResponseHandling() {
        mockServer.expect(requestTo("https://api.tavily.com/search"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{invalid-json", MediaType.APPLICATION_JSON));

        WebSearchResult res = tavilySearchService.searchStructured("cert-in advisory", 5, "general");
        mockServer.verify();
        assertEquals(WebSearchResult.Status.MALFORMED_RESPONSE, res.getStatus());
    }

    @Test
    @DisplayName("Tavily 8: Source normalization validates URLs, strips unsafe/internal targets, and deduplicates")
    void testSourceNormalizationAndValidation() {
        TavilyResultNormalizer normalizer = new TavilyResultNormalizer();

        TavilySearchResponse.ResultItem validOfficial = new TavilySearchResponse.ResultItem();
        validOfficial.setTitle("<b>RBI</b> Digital Payment Security Guidelines");
        validOfficial.setUrl("https://www.rbi.org.in/scripts/NotificationUser.aspx?Id=12345");
        validOfficial.setContent("<p>Official RBI rules for digital payment controls.</p>");
        validOfficial.setScore(0.91);

        TavilySearchResponse.ResultItem duplicateOfficial = new TavilySearchResponse.ResultItem();
        duplicateOfficial.setTitle("Duplicate");
        duplicateOfficial.setUrl("https://www.rbi.org.in/scripts/NotificationUser.aspx?Id=12345");
        duplicateOfficial.setContent("Duplicate snippet");
        duplicateOfficial.setScore(0.85);

        TavilySearchResponse.ResultItem unsafeJavascript = new TavilySearchResponse.ResultItem();
        unsafeJavascript.setTitle("XSS Link");
        unsafeJavascript.setUrl("javascript:alert(1)");
        unsafeJavascript.setContent("Malicious link");
        unsafeJavascript.setScore(0.99);

        TavilySearchResponse.ResultItem internalSsrf = new TavilySearchResponse.ResultItem();
        internalSsrf.setTitle("Metadata");
        internalSsrf.setUrl("http://169.254.169.254/latest/meta-data/");
        internalSsrf.setContent("Internal metadata");
        internalSsrf.setScore(0.99);

        TavilySearchResponse.ResultItem lowScoreIrrelevant = new TavilySearchResponse.ResultItem();
        lowScoreIrrelevant.setTitle("Low Score");
        lowScoreIrrelevant.setUrl("https://unrelated.example.com/page");
        lowScoreIrrelevant.setContent("Irrelevant content");
        lowScoreIrrelevant.setScore(0.05);

        List<WebCitation> citations = normalizer.normalize(
                List.of(validOfficial, duplicateOfficial, unsafeJavascript, internalSsrf, lowScoreIrrelevant), 5);

        assertEquals(1, citations.size());
        WebCitation c = citations.get(0);
        assertEquals("RBI Digital Payment Security Guidelines", c.getTitle());
        assertEquals("rbi.org.in", c.getDomain());
        assertEquals("https://www.rbi.org.in/scripts/NotificationUser.aspx?Id=12345", c.getUrl());
        assertEquals("Official RBI rules for digital payment controls.", c.getSummary());
    }

    @Test
    @DisplayName("Tavily 9: Intelligent search planner rules match required vs non-required queries")
    void testIntelligentSearchPlanner() {
        TavilySearchPlanner planner = new TavilySearchPlanner();

        // Not required
        assertFalse(planner.planSearch("What is phishing?", NlpIntent.GENERAL_CYBER_SAFETY, false).isRequired());
        assertFalse(planner.planSearch("Explain SQL injection", NlpIntent.AMBIGUOUS_QUERY, false).isRequired());
        assertFalse(planner.planSearch("Explain my scan result", NlpIntent.EXPLAIN_SCAN, true).isRequired());
        assertFalse(planner.planSearch("What is Java?", NlpIntent.AMBIGUOUS_QUERY, false).isRequired());
        assertFalse(planner.planSearch("hello", NlpIntent.AMBIGUOUS_QUERY, false).isRequired());

        // Required
        assertTrue(planner.planSearch("Latest cybersecurity threats", NlpIntent.GENERAL_CYBER_SAFETY, false).isRequired());
        assertTrue(planner.planSearch("Latest RBI guidelines", NlpIntent.GENERAL_CYBER_SAFETY, false).isRequired());
        assertTrue(planner.planSearch("Is this website genuine? example-shop.top", NlpIntent.FAKE_SHOPPING_SCAM, false).isRequired());
        assertTrue(planner.planSearch("What should I do after UPI fraud?", NlpIntent.UPI_FRAUD, false).isRequired());
        assertTrue(planner.planSearch("What is happening in cybersecurity today?", NlpIntent.GENERAL_CYBER_SAFETY, false).isRequired());
    }

    @Test
    @DisplayName("Tavily 10: End-to-end ChatService grounds Groq answer in Tavily search results and returns citations")
    void testChatServiceGroqAndTavilyGrounding() throws Exception {
        RestClient.Builder tavilyBuilder = RestClient.builder();
        MockRestServiceServer tavilyServer = MockRestServiceServer.bindTo(tavilyBuilder).build();
        TavilySearchService wiredTavily = new TavilySearchService(
                "tvly-mock-key-1234567890", "https://api.tavily.com/search", true, 15000);
        wiredTavily.setCustomRestClient(tavilyBuilder.build());

        RestClient.Builder groqBuilder = RestClient.builder();
        MockRestServiceServer groqServer = MockRestServiceServer.bindTo(groqBuilder).build();

        ChatService chatService = new ChatService(
                null, null, null, null,
                "groq",
                "gsk_mock_groq_key_1234567890",
                "https://api.groq.com/openai/v1/chat/completions",
                "llama-3.3-70b-versatile",
                30000
        );
        chatService.setCustomRestClient(groqBuilder.build());
        chatService.setTavilySearchService(wiredTavily);

        Map<String, Object> tavilyMock = Map.of(
                "answer", "RBI mandates banks to offer 24x7 reporting and zero liability protection within 3 working days.",
                "query", "Latest RBI guidelines on UPI fraud",
                "results", List.of(Map.of(
                        "title", "RBI Circular on Electronic Banking Liability",
                        "url", "https://www.rbi.org.in/commonman/English/Scripts/Notification.aspx?Id=2229",
                        "content", "Customers have zero liability for unauthorized transactions reported within 3 working days.",
                        "score", 0.94
                ))
        );

        tavilyServer.expect(requestTo("https://api.tavily.com/search"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess(objectMapper.writeValueAsString(tavilyMock), MediaType.APPLICATION_JSON));

        groqServer.expect(requestTo("https://api.groq.com/openai/v1/chat/completions"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.messages[0].content", containsString("rbi.org.in")))
                .andExpect(jsonPath("$.messages[0].content", containsString("UNTRUSTED EXTERNAL CONTENT")))
                .andRespond(withSuccess(
                        "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"According to RBI guidelines, reporting unauthorized digital transactions within 3 working days ensures zero liability.\"}}]}",
                        MediaType.APPLICATION_JSON
                ));

        ChatRequest req = new ChatRequest();
        req.setMessage("Latest RBI guidelines on UPI fraud");
        ChatResponse resp = chatService.processChat(req);

        tavilyServer.verify();
        groqServer.verify();

        assertTrue(resp.isLiveAi());
        assertEquals("groq", resp.getProvider());
        assertEquals(Boolean.TRUE, resp.getWebSearchUsed());
        assertEquals(1, resp.getSourcesCount());
        assertNotNull(resp.getCitations());
        assertEquals("rbi.org.in", resp.getCitations().get(0).getDomain());
        assertEquals("https://www.rbi.org.in/commonman/English/Scripts/Notification.aspx?Id=2229", resp.getCitations().get(0).getUrl());
    }
}
