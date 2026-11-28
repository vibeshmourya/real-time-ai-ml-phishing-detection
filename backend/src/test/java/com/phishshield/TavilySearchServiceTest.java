package com.phishshield;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.phishshield.service.TavilySearchService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Map;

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
        tavilySearchService = new TavilySearchService("tvly-mock-key-1234567890", "https://api.tavily.com/search", true, 5000);
        restClientBuilder = RestClient.builder();
        mockServer = MockRestServiceServer.bindTo(restClientBuilder).build();
        tavilySearchService.setCustomRestClient(restClientBuilder.build());
    }

    @Test
    @DisplayName("Tavily 1: Configuration check and key masking")
    void testConfigurationAndMasking() {
        assertTrue(tavilySearchService.isConfigured());
        String masked = tavilySearchService.getMaskedApiKey();
        assertTrue(masked.startsWith("tvly-"));
        assertTrue(masked.contains("***"));
        assertFalse(masked.contains("1234567890"));

        TavilySearchService empty = new TavilySearchService("", "https://api.tavily.com/search", true, 5000);
        assertFalse(empty.isConfigured());
    }

    @Test
    @DisplayName("Tavily 2: Successful search returns structured findings")
    void testSuccessfulSearch() throws Exception {
        Map<String, Object> mockResult = Map.of(
                "title", "SBI Fake KYC Alert",
                "url", "https://cybercrime.gov.in/advisories/sbi-alert",
                "content", "Fraudsters are circulating fake APK links claiming SBI KYC updates."
        );
        Map<String, Object> mockTavilyResp = Map.of(
                "answer", "The domain sbi-kyc.top is a known phishing domain targeting SBI customers.",
                "query", "is sbi-kyc.top a scam",
                "results", List.of(mockResult)
        );

        mockServer.expect(requestTo("https://api.tavily.com/search"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.api_key").value("tvly-mock-key-1234567890"))
                .andExpect(jsonPath("$.query").value("is sbi-kyc.top a scam"))
                .andRespond(withSuccess(objectMapper.writeValueAsString(mockTavilyResp), MediaType.APPLICATION_JSON));

        String json = tavilySearchService.search("is sbi-kyc.top a scam", 2);
        mockServer.verify();

        assertNotNull(json);
        assertTrue(json.contains("sbi-kyc.top is a known phishing domain"));
        assertTrue(json.contains("SBI Fake KYC Alert"));
    }

    @Test
    @DisplayName("Tavily 3: Error handling without leaking secrets")
    void testErrorHandling() {
        mockServer.expect(requestTo("https://api.tavily.com/search"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED).body("{\"detail\": \"Unauthorized tvly-mock-key-1234567890\"}"));

        String result = tavilySearchService.search("test query", 2);
        assertNotNull(result);
        assertTrue(result.contains("search_error"));
        assertFalse(result.contains("1234567890"));
    }
}

