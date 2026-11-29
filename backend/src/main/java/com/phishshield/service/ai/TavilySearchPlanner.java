package com.phishshield.service.ai;

import com.phishshield.nlp.NlpIntent;
import com.phishshield.util.SensitiveDataScrubber;
import org.springframework.stereotype.Component;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Intelligent search decision and query builder for Tavily web retrieval.
 * Ensures web research runs only when external/current verification adds value,
 * avoiding unnecessary searches on greetings, static definitions, or existing scan explanations.
 */
@Component
public class TavilySearchPlanner {

    private static final Pattern GREETING_PATTERN = Pattern.compile(
            "^(?:hi|hello|hey|namaste|good morning|good afternoon|good evening|thanks|thank you)[!.,\\s]*$"
    );
    private static final Pattern EXPLICIT_WEB_SEARCH_PATTERN = Pattern.compile(
            "\\b(search the web|web search|search online|look up online|check online|find online|latest news|happening in cybersecurity|cybersecurity today|news today)\\b"
    );
    private static final Pattern TEMPORAL_OR_CURRENT_PATTERN = Pattern.compile(
            "\\b(latest|recent|recently|current|currently|today|this week|this month|trending|new scam|new phishing|emerging|2025|2026|2027|advisory|advisories|guideline|guidelines|circular|rbi|npci|cert-in|cert in|sebi|trai|cve-\\d+|zero-day|zero day|vulnerability|vulnerabilities|data breach|ransomware campaign|phishing campaign|malware campaign)\\b"
    );
    private static final Pattern PROCEDURE_VERIFICATION_PATTERN = Pattern.compile(
            "\\b(upi fraud procedure|after upi fraud|what should i do after upi|report upi fraud|cybercrime\\.gov\\.in|ceir\\.gov\\.in|official cybercrime|rbi zero liability)\\b"
    );
    private static final Pattern WEBSITE_GENUINENESS_PATTERN = Pattern.compile(
            "\\b(genuine|legit|legitimate|authentic|real or fake|fake or real|scam report|is this website|is this site|verify website)\\b"
    );
    private static final Pattern STATIC_EDUCATIONAL_PREFIX = Pattern.compile(
            "^(?:what is|what are|define|explain|meaning of|difference between|how does)\\b"
    );

    public static class SearchPlan {
        private final boolean required;
        private final String searchQuery;
        private final String topic;
        private final String reason;

        public SearchPlan(boolean required, String searchQuery, String topic, String reason) {
            this.required = required;
            this.searchQuery = searchQuery;
            this.topic = topic;
            this.reason = reason;
        }

        public boolean isRequired() { return required; }
        public String getSearchQuery() { return searchQuery; }
        public String getTopic() { return topic; }
        public String getReason() { return reason; }
    }

    public SearchPlan planSearch(String rawUserMessage, NlpIntent intent, boolean hasScanContext) {
        if (rawUserMessage == null || rawUserMessage.isBlank()) {
            return new SearchPlan(false, "", "general", "Empty message");
        }

        String scrubbed = SensitiveDataScrubber.scrub(rawUserMessage);
        String lower = scrubbed.toLowerCase(Locale.ROOT).trim();

        // 1. Skip general greetings
        if (GREETING_PATTERN.matcher(lower).matches()) {
            return new SearchPlan(false, "", "general", "General greeting");
        }

        boolean explicitWeb = EXPLICIT_WEB_SEARCH_PATTERN.matcher(lower).find();
        boolean temporalOrCurrent = TEMPORAL_OR_CURRENT_PATTERN.matcher(lower).find();
        boolean procedureVerify = PROCEDURE_VERIFICATION_PATTERN.matcher(lower).find();
        boolean genuinenessCheck = WEBSITE_GENUINENESS_PATTERN.matcher(lower).find();

        // 2. Skip scan result explanation / internal account queries unless user explicitly requests live web lookup
        if ((hasScanContext || intent == NlpIntent.EXPLAIN_SCAN || intent == NlpIntent.USER_SCAN_HISTORY
                || intent == NlpIntent.TRANSACTION_SUMMARY || intent == NlpIntent.TRANSACTION_CATEGORIZE
                || intent == NlpIntent.TRANSACTION_DISCREPANCY || intent == NlpIntent.ASSISTANT_IDENTITY)
                && !explicitWeb) {
            return new SearchPlan(false, "", "general", "Internal scan/account/identity query");
        }

        // 3. Skip static conceptual/educational/programming questions when no current/verification signal exists
        if (STATIC_EDUCATIONAL_PREFIX.matcher(lower).find()
                && !explicitWeb && !temporalOrCurrent && !procedureVerify && !genuinenessCheck) {
            return new SearchPlan(false, "", "general", "Static conceptual question");
        }

        // 4. Required cases
        if (explicitWeb) {
            String topic = (lower.contains("news") || lower.contains("today") || lower.contains("happening"))
                    ? "news" : "general";
            return new SearchPlan(true, constructSearchQuery(scrubbed, intent), topic, "Explicit web search request");
        }

        if (temporalOrCurrent) {
            String topic = (lower.contains("today") || lower.contains("threat") || lower.contains("campaign") || lower.contains("breach"))
                    ? "news" : "general";
            return new SearchPlan(true, constructSearchQuery(scrubbed, intent), topic, "Current threats, advisories, or guidelines");
        }

        if (procedureVerify) {
            return new SearchPlan(true, constructSearchQuery(scrubbed, intent), "general", "Current official fraud procedure");
        }

        if (genuinenessCheck && !lower.contains("what is a fake website") && !lower.contains("how do i recognize")) {
            return new SearchPlan(true, constructSearchQuery(scrubbed, intent), "general", "Website genuineness verification");
        }

        return new SearchPlan(false, "", "general", "No external search required");
    }

    public String constructSearchQuery(String scrubbedMessage, NlpIntent intent) {
        String cleaned = scrubbedMessage
                .replaceAll("(?i)^(?:can you |please |could you )?(?:search the web for|search online for|look up online|web search:?|search:?)", "")
                .replaceAll("\\[REDACTED_[A-Z_]+\\]", "")
                .replaceAll("\\s+", " ")
                .trim();

        if (cleaned.isBlank()) {
            cleaned = scrubbedMessage.trim();
        }

        String lower = cleaned.toLowerCase(Locale.ROOT);
        if ((lower.contains("upi") || lower.contains("rbi") || lower.contains("npci") || lower.contains("1930"))
                && !lower.contains("india") && !lower.contains("rbi") && !lower.contains("npci")) {
            cleaned = cleaned + " India official";
        }

        if (cleaned.length() > 300) {
            cleaned = cleaned.substring(0, 300).trim();
        }
        return cleaned;
    }
}
