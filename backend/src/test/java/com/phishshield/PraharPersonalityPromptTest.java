package com.phishshield;

import com.phishshield.dto.request.ChatMessageDto;
import com.phishshield.dto.request.ChatRequest;
import com.phishshield.dto.response.ChatResponse;
import com.phishshield.nlp.DialogueContext;
import com.phishshield.nlp.IntentClassifier;
import com.phishshield.nlp.NlpIntent;
import com.phishshield.nlp.NlpNormalizer;
import com.phishshield.service.ChatService;
import com.phishshield.service.ChatService.ResponseDetailLevel;
import com.phishshield.service.ai.PraharSystemPromptBuilder;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Optional;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class PraharPersonalityPromptTest {

    private final PraharSystemPromptBuilder promptBuilder = new PraharSystemPromptBuilder();

    @Test
    @DisplayName("Personality 1: System prompt embeds Ask Prahar identity, mission, and safety boundaries")
    void testIdentityAndSafetyBoundaries() {
        ChatRequest req = new ChatRequest();
        req.setMessage("I lost money to a scammer");
        IntentClassifier.ClassificationResult cls = new IntentClassifier.ClassificationResult(NlpIntent.UPI_FRAUD, 0.95, false);

        String prompt = promptBuilder.build(req, cls, new DialogueContext(), ResponseDetailLevel.DEFAULT, Optional.empty());

        assertTrue(prompt.contains("You are Ask Prahar, the intelligent cybersecurity and digital safety assistant of Prahar 2.0."));
        assertTrue(prompt.contains("Your mission is to help citizens, students, employees and families"));
        assertTrue(prompt.contains("You are friendly, intelligent, reliable, context-aware and security-focused."));
        assertTrue(prompt.contains("1930"));
        assertTrue(prompt.contains("https://cybercrime.gov.in/"));
        assertTrue(prompt.contains("NEVER guarantee fund recovery"));
        assertTrue(prompt.contains("https://www.ceir.gov.in/"));
        assertTrue(prompt.contains("Never falsely guarantee that a website is safe"));
        assertTrue(prompt.contains("Do not present yourself as a replacement for banks, law enforcement, or official authorities"));
    }

    @Test
    @DisplayName("Personality 2: Language detection supports English, Hindi (Devanagari & Hinglish), and Kannada (Script & Kanglish)")
    void testMultilingualLanguageSignals() {
        assertEquals("en", NlpNormalizer.detectLanguageSignal("What is phishing?"));
        assertEquals("hi", NlpNormalizer.detectLanguageSignal("मेरे बैंक खाते से पैसे कट गए हैं"));
        assertEquals("hi-en", NlpNormalizer.detectLanguageSignal("mera 5000 rs kat gaya kya kare"));
        assertEquals("kn", NlpNormalizer.detectLanguageSignal("ನನ್ನ ಫೋನ್ ಕಳ್ಳತನವಾಗಿದೆ, ನಾನು ಏನು ಮಾಡಬೇಕು?"));
        assertEquals("kn-en", NlpNormalizer.detectLanguageSignal("cyber fraud aadre hege report madi"));

        // Preserves Unicode scripts in normalizeText while keeping ASCII normalization intact
        String normalizedKannada = NlpNormalizer.normalizeText("ನನ್ನ ಫೋನ್ ಕಳ್ಳತನವಾಗಿದೆ?");
        assertFalse(normalizedKannada.isBlank());
        String normalizedHindi = NlpNormalizer.normalizeText("मेरे पैसे कट गए!");
        assertFalse(normalizedHindi.isBlank());
    }

    @Test
    @DisplayName("Personality 3: Conversation language continuity preserves Hindi/Kannada on short follow-ups")
    void testConversationLanguageContinuity() {
        DialogueContext kannadaContext = new DialogueContext();
        kannadaContext.addTurn("user", "ನನ್ನ UPI ಖಾತೆಯಿಂದ ಹಣ ಕಡಿತವಾಗಿದೆ");
        kannadaContext.addTurn("assistant", "ತಕ್ಷಣ ನಿಮ್ಮ ಬ್ಯಾಂಕ್ ಮತ್ತು 1930 ಗೆ ಕರೆ ಮಾಡಿ.");

        ChatRequest followUp = new ChatRequest();
        followUp.setMessage("What next?");
        String resolved = promptBuilder.resolveConversationLanguage(followUp, kannadaContext);
        assertEquals("kn", resolved);

        String prompt = promptBuilder.build(
                followUp,
                new IntentClassifier.ClassificationResult(NlpIntent.UPI_FRAUD, 0.95, true),
                kannadaContext,
                ResponseDetailLevel.DEFAULT,
                Optional.empty()
        );
        assertTrue(prompt.contains("Active Conversation Language Signal: kn."));
        assertTrue(prompt.contains("Respond in clear, natural Kannada"));
    }

    @Test
    @DisplayName("Personality 4: End-to-end Groq prompts reflect Hindi, Kannada, and emergency queries accurately")
    void testMultilingualAndEmergencyQueriesThroughGroq() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

        ChatService chatService = new ChatService(
                null, null, null, null,
                "groq",
                "gsk_personality_test_key_123",
                "https://api.groq.com/openai/v1/chat/completions",
                "llama-3.3-70b-versatile",
                30000
        );
        chatService.setCustomRestClient(builder.build());

        // 1. Hindi Devanagari query
        server.expect(requestTo("https://api.groq.com/openai/v1/chat/completions"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.messages[0].content", containsString("Active Conversation Language Signal: hi.")))
                .andRespond(withSuccess(
                        "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"तुरंत अपने बैंक से संपर्क करें और 1930 पर कॉल करें तथा https://cybercrime.gov.in/ पर शिकायत दर्ज करें।\"}}]}",
                        MediaType.APPLICATION_JSON));

        ChatRequest hindiReq = new ChatRequest();
        hindiReq.setMessage("मेरे खाते से पैसे कट गए, मदद करें");
        ChatResponse hindiResp = chatService.processChat(hindiReq);
        assertTrue(hindiResp.isLiveAi());
        assertTrue(hindiResp.getReply().contains("1930"));

        // 2. Kannada script query with follow-up
        server.reset();
        server.expect(requestTo("https://api.groq.com/openai/v1/chat/completions"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.messages[0].content", containsString("Active Conversation Language Signal: kn.")))
                .andRespond(withSuccess(
                        "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"ತಕ್ಷಣ SIM ಬ್ಲಾಕ್ ಮಾಡಿ ಮತ್ತು https://www.ceir.gov.in/ ನಲ್ಲಿ IMEI ಬ್ಲಾಕ್ ಮಾಡಿ.\"}}]}",
                        MediaType.APPLICATION_JSON));

        ChatRequest knReq = new ChatRequest();
        knReq.setMessage("ನನ್ನ ಫೋನ್ ಕಳವಾಗಿದೆ");
        knReq.setConversationHistory(List.of(new ChatMessageDto("user", "ನನ್ನ ಫೋನ್ ಕಳವಾಗಿದೆ")));
        ChatResponse knResp = chatService.processChat(knReq);
        server.verify();
        assertTrue(knResp.isLiveAi());
        assertTrue(knResp.getReply().contains("ceir.gov.in"));
    }
}
