package com.phishshield;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.phishshield.domain.Role;
import com.phishshield.domain.RoleName;
import com.phishshield.domain.User;
import com.phishshield.dto.request.ChatRequest;
import com.phishshield.repository.ChatConversationRepository;
import com.phishshield.repository.ChatMessageRepository;
import com.phishshield.repository.RoleRepository;
import com.phishshield.repository.URLScanRepository;
import com.phishshield.repository.UserRepository;
import com.phishshield.security.JwtTokenProvider;
import com.phishshield.security.RateLimitingFilter;
import com.phishshield.security.UserPrincipal;
import com.phishshield.service.*;
import com.phishshield.service.ai.PraharToolExecutor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.match.MockRestRequestMatchers;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.result.MockMvcResultMatchers;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Map;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AskPraharEndToEndTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ChatService chatService;

    @Autowired
    private SSRFProtectionService ssrfProtectionService;

    @Autowired
    private RuleEngineService ruleEngineService;

    @Autowired
    private TavilySearchService tavilySearchService;

    @Autowired
    private RateLimitingFilter rateLimitingFilter;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private RoleRepository roleRepository;

    @Autowired
    private URLScanRepository urlScanRepository;

    @Autowired
    private TransactionService transactionService;

    @Autowired
    private FraudIncidentService fraudIncidentService;

    @Autowired
    private ChatConversationRepository conversationRepository;

    @Autowired
    private ChatMessageRepository messageRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private JwtTokenProvider tokenProvider;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private User e2eUser;
    private String jwtToken;

    @BeforeEach
    void setUp() {
        rateLimitingFilter.clearWindows();
        messageRepository.deleteAll();
        conversationRepository.deleteAll();

        Role userRole = roleRepository.findByName(RoleName.ROLE_USER).orElseGet(() ->
                roleRepository.save(Role.builder().name(RoleName.ROLE_USER).description("User").build()));

        e2eUser = userRepository.findByUsername("e2e_prahar_user").orElseGet(() -> userRepository.save(User.builder()
                .username("e2e_prahar_user")
                .email("e2e@prahar.test")
                .passwordHash(passwordEncoder.encode("StrongPass@123"))
                .fullName("E2E User")
                .role(userRole)
                .isActive(true)
                .build()));

        UserPrincipal principal = UserPrincipal.create(e2eUser);
        jwtToken = tokenProvider.generateToken(
                new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities()));
    }

    @AfterEach
    void tearDown() {
        rateLimitingFilter.clearWindows();
        chatService.setCustomRestClient(null);
        chatService.setAiConfiguration("groq", "", null, "llama-3.3-70b-versatile", 30000);
        tavilySearchService.setCustomRestClient(null);
        tavilySearchService.setApiKey("");
        tavilySearchService.clearCache();
    }

    @Test
    @DisplayName("E2E-01: Authenticated HTTP conversation persists history across follow-ups and supports programming & Kannada queries")
    void testAuthenticatedConversationPersistenceAndMultilingualFollowUp() throws Exception {
        RestClient.Builder groqBuilder = RestClient.builder();
        MockRestServiceServer groqServer = MockRestServiceServer.bindTo(groqBuilder).build();
        chatService.setAiConfiguration("groq", "gsk_e2e_test_key_12345",
                "https://api.groq.com/openai/v1/chat/completions", "llama-3.3-70b-versatile", 15000);
        chatService.setCustomRestClient(groqBuilder.build());

        // Turn 1: General secure coding question (outside 22 NLP intents)
        groqServer.expect(MockRestRequestMatchers.requestTo("https://api.groq.com/openai/v1/chat/completions"))
                .andExpect(MockRestRequestMatchers.method(HttpMethod.POST))
                .andExpect(MockRestRequestMatchers.content().string(containsString("SQL injection")))
                .andRespond(withSuccess(objectMapper.writeValueAsString(Map.of(
                        "choices", List.of(Map.of("message", Map.of(
                                "role", "assistant",
                                "content", "Use parameterized PreparedStatement queries in Spring Boot JDBC to prevent SQL injection."
                        )))
                )), MediaType.APPLICATION_JSON));

        ChatRequest turn1 = new ChatRequest();
        turn1.setMessage("How do I prevent SQL injection in Java JDBC?");

        MvcResult turn1Res = mockMvc.perform(post("/api/chat")
                        .characterEncoding("UTF-8")
                        .header("Authorization", "Bearer " + jwtToken)
                        .header("X-Forwarded-For", "198.51.100.88")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(turn1)))
                .andExpect(status().isOk())
                .andExpect(MockMvcResultMatchers.jsonPath("$.success").value(true))
                .andExpect(MockMvcResultMatchers.jsonPath("$.data.liveAi").value(true))
                .andExpect(MockMvcResultMatchers.jsonPath("$.data.provider").value("groq"))
                .andExpect(MockMvcResultMatchers.jsonPath("$.data.conversationId").isNumber())
                .andReturn();

        JsonNode turn1Json = objectMapper.readTree(turn1Res.getResponse().getContentAsString());
        long conversationId = turn1Json.path("data").path("conversationId").asLong();

        // Turn 2: Follow-up omitting conversationHistory, relying on DB memory + Kannada switch
        groqServer.reset();
        groqServer.expect(MockRestRequestMatchers.requestTo("https://api.groq.com/openai/v1/chat/completions"))
                .andExpect(MockRestRequestMatchers.method(HttpMethod.POST))
                .andExpect(MockRestRequestMatchers.content().string(containsString("PreparedStatement")))
                .andExpect(MockRestRequestMatchers.content().string(containsString("Active Conversation Language Signal: kn.")))
                .andRespond(withSuccess(objectMapper.writeValueAsString(Map.of(
                        "choices", List.of(Map.of("message", Map.of(
                                "role", "assistant",
                                "content", "SQL ಇಂಜೆಕ್ಷನ್ ತಡೆಯಲು PreparedStatement ಬಳಸಿ."
                        )))
                )), MediaType.APPLICATION_JSON));

        ChatRequest turn2 = new ChatRequest();
        turn2.setConversationId(conversationId);
        turn2.setMessage("ಕನ್ನಡದಲ್ಲಿ ವಿವರಿಸಿ ಹೇಗೆ ತಡೆಯುವುದು?");

        mockMvc.perform(post("/api/chat")
                        .characterEncoding("UTF-8")
                        .header("Authorization", "Bearer " + jwtToken)
                        .header("X-Forwarded-For", "198.51.100.88")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(turn2)))
                .andExpect(status().isOk())
                .andExpect(MockMvcResultMatchers.jsonPath("$.data.conversationId").value(conversationId))
                .andExpect(MockMvcResultMatchers.jsonPath("$.data.reply").value("SQL ಇಂಜೆಕ್ಷನ್ ತಡೆಯಲು PreparedStatement ಬಳಸಿ."));

        groqServer.verify();

        // Verify persisted DB messages & clean deletion endpoint
        mockMvc.perform(get("/api/chat/conversations/" + conversationId)
                        .header("Authorization", "Bearer " + jwtToken))
                .andExpect(status().isOk())
                .andExpect(MockMvcResultMatchers.jsonPath("$.data.messages.length()").value(4));

        mockMvc.perform(delete("/api/chat/conversations/" + conversationId)
                        .header("Authorization", "Bearer " + jwtToken))
                .andExpect(status().isOk())
                .andExpect(MockMvcResultMatchers.jsonPath("$.success").value(true));
    }

    @Test
    @DisplayName("E2E-02: /api/chat/message serializes Tavily web citations, Hindi guidance, and fallbackUsed cleanly")
    void testWebGroundedHttpChatSerialization() throws Exception {
        RestClient.Builder groqBuilder = RestClient.builder();
        MockRestServiceServer groqServer = MockRestServiceServer.bindTo(groqBuilder).build();
        chatService.setAiConfiguration("groq", "gsk_e2e_test_key_2",
                "https://api.groq.com/openai/v1/chat/completions", "llama-3.3-70b-versatile", 15000);
        chatService.setCustomRestClient(groqBuilder.build());

        RestClient.Builder tavilyBuilder = RestClient.builder();
        MockRestServiceServer tavilyServer = MockRestServiceServer.bindTo(tavilyBuilder).build();
        tavilySearchService.setApiKey("tvly-e2e-test-key-2");
        tavilySearchService.setCustomRestClient(tavilyBuilder.build());

        tavilyServer.expect(MockRestRequestMatchers.requestTo("https://api.tavily.com/search"))
                .andExpect(MockRestRequestMatchers.method(HttpMethod.POST))
                .andRespond(withSuccess(objectMapper.writeValueAsString(Map.of(
                        "answer", "CERT-In warns users about malicious APK phishing.",
                        "results", List.of(Map.of(
                                "title", "CERT-In Banking APK Advisory",
                                "url", "https://www.cert-in.org.in/s2cMainServlet",
                                "content", "Do not sideload banking APK files.",
                                "score", 0.95
                        ))
                )), MediaType.APPLICATION_JSON));

        groqServer.expect(MockRestRequestMatchers.requestTo("https://api.groq.com/openai/v1/chat/completions"))
                .andExpect(MockRestRequestMatchers.method(HttpMethod.POST))
                .andExpect(MockRestRequestMatchers.content().string(containsString("[WEB SEARCH EVIDENCE")))
                .andExpect(MockRestRequestMatchers.content().string(containsString("Active Conversation Language Signal: hi.")))
                .andRespond(withSuccess(objectMapper.writeValueAsString(Map.of(
                        "choices", List.of(Map.of("message", Map.of(
                                "role", "assistant",
                                "content", "नवीनतम CERT-In सलाह के अनुसार अनजान APK डाउनलोड न करें।"
                        )))
                )), MediaType.APPLICATION_JSON));

        ChatRequest req = new ChatRequest();
        req.setMessage("Latest CERT-In phishing warnings क्या हैं?");

        mockMvc.perform(post("/api/chat/message")
                        .characterEncoding("UTF-8")
                        .header("X-Forwarded-For", "198.51.100.89")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isOk())
                .andExpect(MockMvcResultMatchers.jsonPath("$.success").value(true))
                .andExpect(MockMvcResultMatchers.jsonPath("$.data.liveAi").value(true))
                .andExpect(MockMvcResultMatchers.jsonPath("$.data.provider").value("groq"))
                .andExpect(MockMvcResultMatchers.jsonPath("$.data.fallbackUsed").value(false))
                .andExpect(MockMvcResultMatchers.jsonPath("$.data.webSearchUsed").value(true))
                .andExpect(MockMvcResultMatchers.jsonPath("$.data.sourcesCount").value(1))
                .andExpect(MockMvcResultMatchers.jsonPath("$.data.citations[0].domain").value("cert-in.org.in"))
                .andExpect(MockMvcResultMatchers.jsonPath("$.data.citations[0].url").value("https://www.cert-in.org.in/s2cMainServlet"));

        tavilyServer.verify();
        groqServer.verify();
    }

    @Test
    @DisplayName("E2E-03: Authorized Prahar tools (analyze_url, transactions, incidents) execute safely and block SSRF")
    void testAuthorizedInternalToolsSuite() {
        PraharToolExecutor executor = new PraharToolExecutor(
                ssrfProtectionService,
                ruleEngineService,
                urlScanRepository,
                userRepository,
                transactionService,
                fraudIncidentService,
                tavilySearchService
        );
        PraharToolExecutor.ToolExecutionContext authCtx = new PraharToolExecutor.ToolExecutionContext(e2eUser.getId());

        String safeUrlEval = executor.executeTool("analyze_url", "{\"url\":\"https://login-verify-sbi-update.xyz\"}", authCtx);
        assertTrue(safeUrlEval.contains("riskScore"));
        assertTrue(safeUrlEval.contains("login-verify-sbi-update.xyz"));

        String ssrfBlocked = executor.executeTool("analyze_url", "{\"url\":\"http://127.0.0.1:8080/internal\"}", authCtx);
        assertTrue(ssrfBlocked.contains("\"blocked\":true"));

        String txnSummary = executor.executeTool("get_transaction_summary", "{}", authCtx);
        assertTrue(txnSummary.contains("totalInflows"));

        String incidents = executor.executeTool("get_user_incidents", "{}", authCtx);
        assertTrue(incidents.contains("recentIncidents"));
    }
}
