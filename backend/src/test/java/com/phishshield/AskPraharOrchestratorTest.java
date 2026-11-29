package com.phishshield;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.phishshield.domain.*;
import com.phishshield.dto.request.ChatMessageDto;
import com.phishshield.dto.request.ChatRequest;
import com.phishshield.dto.response.ChatConversationDto;
import com.phishshield.dto.response.ChatResponse;
import com.phishshield.exception.ResourceNotFoundException;
import com.phishshield.repository.ChatConversationRepository;
import com.phishshield.repository.ChatMessageRepository;
import com.phishshield.repository.RoleRepository;
import com.phishshield.repository.URLScanRepository;
import com.phishshield.repository.UserRepository;
import com.phishshield.security.UserPrincipal;
import com.phishshield.service.*;
import com.phishshield.service.ai.PraharToolExecutor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

@SpringBootTest
@ActiveProfiles("test")
class AskPraharOrchestratorTest {

    @Autowired
    private URLScanRepository urlScanRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private RoleRepository roleRepository;

    @Autowired
    private TransactionService transactionService;

    @Autowired
    private FraudIncidentService fraudIncidentService;

    @Autowired
    private ChatHistoryService chatHistoryService;

    @Autowired
    private ChatConversationRepository conversationRepository;

    @Autowired
    private ChatMessageRepository messageRepository;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private User userA;
    private User userB;

    @BeforeEach
    void setUp() {
        SecurityContextHolder.clearContext();
        messageRepository.deleteAll();
        conversationRepository.deleteAll();
        urlScanRepository.deleteAll();

        Role role = roleRepository.findByName(RoleName.ROLE_USER)
                .orElseGet(() -> roleRepository.save(Role.builder().name(RoleName.ROLE_USER).description("User").build()));

        userA = userRepository.findByUsername("orch_user_a")
                .orElseGet(() -> userRepository.save(User.builder()
                        .username("orch_user_a")
                        .email("orch_a@prahar.internal")
                        .passwordHash("hashed")
                        .role(role)
                        .isActive(true)
                        .build()));

        userB = userRepository.findByUsername("orch_user_b")
                .orElseGet(() -> userRepository.save(User.builder()
                        .username("orch_user_b")
                        .email("orch_b@prahar.internal")
                        .passwordHash("hashed")
                        .role(role)
                        .isActive(true)
                        .build()));
    }

    private ChatService buildWiredChatService(MockRestServiceServer[] groqOut, MockRestServiceServer[] tavilyOut) {
        RestClient.Builder groqBuilder = RestClient.builder();
        groqOut[0] = MockRestServiceServer.bindTo(groqBuilder).build();

        ChatService service = new ChatService(
                urlScanRepository,
                userRepository,
                transactionService,
                fraudIncidentService,
                "groq",
                "gsk_orch_mock_key_12345",
                "https://api.groq.com/openai/v1/chat/completions",
                "llama-3.3-70b-versatile",
                30000
        );
        service.setCustomRestClient(groqBuilder.build());

        RestClient.Builder tavilyBuilder = RestClient.builder();
        tavilyOut[0] = MockRestServiceServer.bindTo(tavilyBuilder).build();
        TavilySearchService tavily = new TavilySearchService(
                "tvly-orch-mock-key-12345",
                "https://api.tavily.com/search",
                true,
                15000
        );
        tavily.setCustomRestClient(tavilyBuilder.build());
        service.setTavilySearchService(tavily);
        return service;
    }

    private void authenticateAs(User user) {
        UserPrincipal principal = UserPrincipal.create(user);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities()));
    }

    @Test
    @DisplayName("Orch 1: General & cybersecurity conceptual queries route to Groq without unnecessary Tavily search")
    void testGeneralAndCybersecurityWithoutSearch() {
        MockRestServiceServer[] groqServer = new MockRestServiceServer[1];
        MockRestServiceServer[] tavilyServer = new MockRestServiceServer[1];
        ChatService service = buildWiredChatService(groqServer, tavilyServer);

        groqServer[0].expect(requestTo("https://api.groq.com/openai/v1/chat/completions"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess(
                        "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"Phishing is a social engineering attack impersonating trusted entities.\"}}]}",
                        MediaType.APPLICATION_JSON));

        ChatRequest req = new ChatRequest();
        req.setMessage("What is phishing?");
        ChatResponse resp = service.processChat(req);

        groqServer[0].verify();
        tavilyServer[0].verify(); // 0 requests expected
        assertTrue(resp.isLiveAi());
        assertEquals("groq", resp.getProvider());
        assertEquals(Boolean.FALSE, resp.getWebSearchUsed());
        assertEquals(0, resp.getSourcesCount());
    }

    @Test
    @DisplayName("Orch 2: Current-information query triggers Tavily routing, Groq synthesis, and citations")
    void testCurrentInfoTavilyRouting() throws Exception {
        MockRestServiceServer[] groqServer = new MockRestServiceServer[1];
        MockRestServiceServer[] tavilyServer = new MockRestServiceServer[1];
        ChatService service = buildWiredChatService(groqServer, tavilyServer);

        Map<String, Object> tavilyMock = Map.of(
                "answer", "CERT-In issued an advisory on recent banking APK phishing campaigns.",
                "query", "Latest cybersecurity threats",
                "results", List.of(Map.of(
                        "title", "CERT-In Advisory on Malicious APKs",
                        "url", "https://www.cert-in.org.in/s2cMainServlet?pageid=PUBVLNOTES01",
                        "content", "CERT-In warns citizens against fake banking APKs circulating over messaging apps.",
                        "score", 0.95
                ))
        );

        tavilyServer[0].expect(requestTo("https://api.tavily.com/search"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess(objectMapper.writeValueAsString(tavilyMock), MediaType.APPLICATION_JSON));

        groqServer[0].expect(requestTo("https://api.groq.com/openai/v1/chat/completions"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.messages[0].content", containsString("cert-in.org.in")))
                .andRespond(withSuccess(
                        "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"Recent CERT-In advisories warn against fake banking APK campaigns.\"}}]}",
                        MediaType.APPLICATION_JSON));

        ChatRequest req = new ChatRequest();
        req.setMessage("Latest cybersecurity threats");
        ChatResponse resp = service.processChat(req);

        tavilyServer[0].verify();
        groqServer[0].verify();
        assertEquals(Boolean.TRUE, resp.getWebSearchUsed());
        assertEquals(1, resp.getSourcesCount());
        assertEquals("cert-in.org.in", resp.getCitations().get(0).getDomain());
    }

    @Test
    @DisplayName("Orch 3: Multi-turn follow-up resolution preserves context across turns")
    void testMultiTurnFollowUpContext() {
        MockRestServiceServer[] groqServer = new MockRestServiceServer[1];
        MockRestServiceServer[] tavilyServer = new MockRestServiceServer[1];
        ChatService service = buildWiredChatService(groqServer, tavilyServer);

        groqServer[0].expect(requestTo("https://api.groq.com/openai/v1/chat/completions"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.messages[1].content").value("I clicked a suspicious link"))
                .andExpect(jsonPath("$.messages[2].content").value("Close the tab. Did you enter a password or OTP?"))
                .andExpect(jsonPath("$.messages[3].content").value("What if I already clicked it and entered my password?"))
                .andRespond(withSuccess(
                        "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"Change your password immediately from a clean device and revoke active sessions.\"}}]}",
                        MediaType.APPLICATION_JSON));

        ChatRequest followUp = new ChatRequest();
        followUp.setMessage("What if I already clicked it and entered my password?");
        followUp.setConversationHistory(List.of(
                new ChatMessageDto("user", "I clicked a suspicious link"),
                new ChatMessageDto("assistant", "Close the tab. Did you enter a password or OTP?")
        ));

        ChatResponse resp = service.processChat(followUp);
        groqServer[0].verify();
        assertTrue(resp.isLiveAi());
        assertTrue(resp.isFollowUp());
        assertTrue(resp.getReply().contains("Change your password"));
    }

    @Test
    @DisplayName("Orch 4: Groq internal tool invocation (get_user_scan_history & analyze_url) succeeds for authorized user")
    void testAuthorizedInternalToolInvocation() throws Exception {
        authenticateAs(userA);

        URLScan scanA = URLScan.builder()
                .user(userA)
                .url("https://fake-bank.top/login")
                .normalizedUrl("https://fake-bank.top/login")
                .domain("fake-bank.top")
                .riskScore(88)
                .riskLevel(RiskLevel.HIGH_RISK)
                .threatCategory(ThreatCategory.BANKING_PHISHING)
                .build();
        urlScanRepository.save(scanA);

        MockRestServiceServer[] groqServer = new MockRestServiceServer[1];
        MockRestServiceServer[] tavilyServer = new MockRestServiceServer[1];
        ChatService service = buildWiredChatService(groqServer, tavilyServer);

        String step1 = objectMapper.writeValueAsString(Map.of(
                "choices", List.of(Map.of("message", Map.of(
                        "role", "assistant",
                        "tool_calls", List.of(Map.of(
                                "id", "call_hist_1",
                                "type", "function",
                                "function", Map.of("name", "get_user_scan_history", "arguments", "{}")
                        ))
                )))
        ));
        String step2 = objectMapper.writeValueAsString(Map.of(
                "choices", List.of(Map.of("message", Map.of(
                        "role", "assistant",
                        "content", "Your recent scan of https://fake-bank.top/login was flagged HIGH_RISK (88/100)."
                )))
        ));

        groqServer[0].expect(requestTo("https://api.groq.com/openai/v1/chat/completions"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess(step1, MediaType.APPLICATION_JSON));
        groqServer[0].expect(requestTo("https://api.groq.com/openai/v1/chat/completions"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.messages[3].role").value("tool"))
                .andExpect(jsonPath("$.messages[3].content", containsString("fake-bank.top")))
                .andRespond(withSuccess(step2, MediaType.APPLICATION_JSON));

        ChatRequest req = new ChatRequest();
        req.setMessage("Show my recent scans");
        ChatResponse resp = service.processChat(req);

        groqServer[0].verify();
        assertTrue(resp.isLiveAi());
        assertTrue(resp.getReply().contains("fake-bank.top"));
    }

    @Test
    @DisplayName("Orch 5: Unauthorized or arbitrary tool call from LLM is rejected by allowlist")
    void testUnauthorizedToolRejection() throws Exception {
        PraharToolExecutor executor = new PraharToolExecutor(
                null, null, urlScanRepository, userRepository, transactionService, fraudIncidentService, null);

        assertFalse(executor.isToolAllowed("execute_sql"));
        assertFalse(executor.isToolAllowed("run_shell_command"));
        assertTrue(executor.isToolAllowed("analyze_url"));

        PraharToolExecutor.ToolExecutionContext ctx = new PraharToolExecutor.ToolExecutionContext(userA.getId());
        String resultJson = executor.executeTool("execute_sql", "{\"query\":\"DROP TABLE users\"}", ctx);

        assertTrue(resultJson.contains("\"authorized\":false"));
        assertTrue(resultJson.contains("Unauthorized or unsupported tool"));
        assertEquals(List.of("execute_sql"), ctx.getRejectedTools());

        // Unauthenticated invocation of personal data tool is also rejected
        PraharToolExecutor.ToolExecutionContext anonCtx = new PraharToolExecutor.ToolExecutionContext(null);
        String anonResult = executor.executeTool("get_transaction_summary", "{}", anonCtx);
        assertTrue(anonResult.contains("\"authorized\":false"));
        assertTrue(anonResult.contains("Authentication required"));
    }

    @Test
    @DisplayName("Orch 6: Scan ownership enforcement blocks User B from inspecting User A's private scan via tool")
    void testScanOwnershipEnforcementInTool() {
        URLScan privateScanA = URLScan.builder()
                .user(userA)
                .url("https://private-user-a-target.com")
                .normalizedUrl("https://private-user-a-target.com")
                .domain("private-user-a-target.com")
                .riskScore(75)
                .riskLevel(RiskLevel.HIGH_RISK)
                .threatCategory(ThreatCategory.BANKING_PHISHING)
                .build();
        privateScanA = urlScanRepository.save(privateScanA);

        PraharToolExecutor executor = new PraharToolExecutor(
                null, null, urlScanRepository, userRepository, transactionService, fraudIncidentService, null);

        // User B attempt -> denied, URL not leaked
        PraharToolExecutor.ToolExecutionContext ctxB = new PraharToolExecutor.ToolExecutionContext(userB.getId());
        String resB = executor.executeTool("explain_scan_result", "{\"scan_id\":" + privateScanA.getId() + "}", ctxB);
        assertTrue(resB.contains("\"authorized\":false"));
        assertFalse(resB.contains("private-user-a-target.com"));

        // User A attempt -> allowed
        PraharToolExecutor.ToolExecutionContext ctxA = new PraharToolExecutor.ToolExecutionContext(userA.getId());
        String resA = executor.executeTool("explain_scan_result", "{\"scan_id\":" + privateScanA.getId() + "}", ctxA);
        assertTrue(resA.contains("private-user-a-target.com"));
        assertTrue(resA.contains("75"));
    }

    @Test
    @DisplayName("Orch 7: DB-backed conversation history retrieval loads prior turns and enforces ownership")
    void testDbBackedConversationMemoryAndOwnership() {
        ChatConversationDto conv = chatHistoryService.createConversation(userA.getId(), "Phishing Q&A");
        chatHistoryService.appendMessage(conv.getId(), userA.getId(), "user", "What is phishing?", null, false, "GENERAL_CYBER_SAFETY");
        chatHistoryService.appendMessage(conv.getId(), userA.getId(), "assistant", "Phishing impersonates trusted entities.", "groq", true, "GENERAL_CYBER_SAFETY");

        List<ChatMessageDto> history = chatHistoryService.getRecentConversationHistory(conv.getId(), userA.getId(), 10);
        assertEquals(2, history.size());
        assertEquals("user", history.get(0).getRole());
        assertEquals("What is phishing?", history.get(0).getContent());
        assertEquals("assistant", history.get(1).getRole());

        // User B must be denied access to User A's conversation history
        assertThrows(ResourceNotFoundException.class, () ->
                chatHistoryService.getRecentConversationHistory(conv.getId(), userB.getId(), 10));
    }
}
