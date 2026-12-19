package com.phishshield;

import com.phishshield.dto.response.MLPredictionResult;
import com.phishshield.security.JwtTokenProvider;
import com.phishshield.service.MLServiceClient;
import org.junit.jupiter.api.Test;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class ProductionReadinessSecurityTest {

    private static final String DEV_PLACEHOLDER = "404E635266556A586E3272357538782F413F4428472B4B6250645367566B5970";

    @Test
    void prodProfileRejectsMissingJwtSecret() {
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("prod");
        IllegalStateException ex = assertThrows(
                IllegalStateException.class,
                () -> new JwtTokenProvider("", 86400000L, env)
        );
        assertTrue(ex.getMessage().contains("Production JWT_SECRET"));
    }

    @Test
    void prodProfileRejectsShortJwtSecret() {
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("prod");
        assertThrows(
                IllegalStateException.class,
                () -> new JwtTokenProvider("too-short-secret", 86400000L, env)
        );
    }

    @Test
    void prodProfileRejectsKnownDevPlaceholderJwtSecret() {
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("prod");
        assertThrows(
                IllegalStateException.class,
                () -> new JwtTokenProvider(DEV_PLACEHOLDER, 86400000L, env)
        );
    }

    @Test
    void prodProfileAcceptsStrongRandomJwtSecret() {
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("prod");
        String strongSecret = "9f8c7b6a5d4e3f2a1b0c9d8e7f6a5b4c3d2e1f0a9b8c7d6e5f4a3b2c1d0e9f8a";
        JwtTokenProvider provider = new JwtTokenProvider(strongSecret, 86400000L, env);
        assertEquals(86400000L, provider.getExpirationMs());
    }

    @Test
    void mlServiceClientAttachesApiKeyHeaderWhenConfigured() {
        RestTemplate restTemplate = new RestTemplate();
        MockRestServiceServer server = MockRestServiceServer.createServer(restTemplate);

        MLServiceClient client = new MLServiceClient(new RestTemplateBuilder(), "http://ml-service:8000", 3000, "prod-ml-secret-key-123");
        client.setRestTemplate(restTemplate);

        server.expect(requestTo("http://ml-service:8000/predict"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("X-ML-API-Key", "prod-ml-secret-key-123"))
                .andRespond(withSuccess(
                        "{\"success\":true,\"url\":\"https://example.com\",\"prediction\":\"SAFE\",\"risk_level\":\"SAFE\",\"risk_score\":5,\"ml_probability\":0.05,\"confidence\":0.95,\"threat_category\":\"BENIGN\",\"explanation\":[],\"model\":{\"name\":\"Logistic Regression\",\"version\":\"1.0.0\"},\"execution_time_ms\":12.0}",
                        MediaType.APPLICATION_JSON
                ));

        MLPredictionResult res = client.predictUrlTyped("https://example.com");
        assertTrue(res.isAvailable());
        assertEquals("SAFE", res.getPrediction());
        server.verify();
    }
}
