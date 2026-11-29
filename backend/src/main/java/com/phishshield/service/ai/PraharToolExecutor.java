package com.phishshield.service.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.phishshield.domain.ThreatIndicator;
import com.phishshield.domain.URLScan;
import com.phishshield.domain.User;
import com.phishshield.dto.ai.WebCitation;
import com.phishshield.dto.ai.WebSearchResult;
import com.phishshield.dto.response.FraudIncidentDto;
import com.phishshield.dto.response.TransactionSummaryDto;
import com.phishshield.exception.SSRFSecurityException;
import com.phishshield.repository.URLScanRepository;
import com.phishshield.repository.UserRepository;
import com.phishshield.service.FraudIncidentService;
import com.phishshield.service.RuleEngineService;
import com.phishshield.service.SSRFProtectionService;
import com.phishshield.service.TavilySearchService;
import com.phishshield.service.TransactionService;
import com.phishshield.util.SensitiveDataScrubber;
import com.phishshield.util.UrlNormalizationUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

import java.util.*;

/**
 * Central allowlisted internal tool registry and validator for Ask Prahar.
 * Every LLM tool invocation is verified against an explicit allowlist and enforced
 * with SSRF protection, user authentication, and resource ownership checks.
 */
@Component
public class PraharToolExecutor {

    private static final Logger log = LoggerFactory.getLogger(PraharToolExecutor.class);

    public static final Set<String> ALLOWED_TOOLS = Set.of(
            "analyze_url",
            "explain_scan_result",
            "search_threat_intelligence",
            "get_user_scan_history",
            "get_transaction_summary",
            "get_user_incidents"
    );

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final SSRFProtectionService ssrfProtectionService;
    private final RuleEngineService ruleEngineService;
    private final URLScanRepository urlScanRepository;
    private final UserRepository userRepository;
    private final TransactionService transactionService;
    private final FraudIncidentService fraudIncidentService;
    private final TavilySearchService tavilySearchService;

    public static class ToolExecutionContext {
        private final Long currentUserId;
        private final List<WebCitation> citations = new ArrayList<>();
        private final List<String> toolsExecuted = new ArrayList<>();
        private final List<String> rejectedTools = new ArrayList<>();
        private final Map<String, String> searchEvidenceCache = new HashMap<>();
        private int toolSearchCount = 0;
        private boolean webSearchUsed = false;

        public ToolExecutionContext(Long currentUserId) {
            this.currentUserId = currentUserId;
        }

        public Long getCurrentUserId() { return currentUserId; }
        public List<WebCitation> getCitations() { return citations; }
        public List<String> getToolsExecuted() { return toolsExecuted; }
        public List<String> getRejectedTools() { return rejectedTools; }
        public boolean isWebSearchUsed() { return webSearchUsed; }
        public void markWebSearchUsed() { this.webSearchUsed = true; }
        public int getToolSearchCount() { return toolSearchCount; }
        public void incrementToolSearchCount() { this.toolSearchCount++; }

        public void recordSearchEvidence(String query, String evidence) {
            String key = normalizeQueryKey(query);
            if (!key.isEmpty() && evidence != null && !evidence.isBlank()) {
                searchEvidenceCache.put(key, evidence);
            }
        }

        public String findCachedSearchEvidence(String query) {
            String key = normalizeQueryKey(query);
            return key.isEmpty() ? null : searchEvidenceCache.get(key);
        }

        private String normalizeQueryKey(String query) {
            if (query == null) return "";
            return query.toLowerCase(Locale.ROOT)
                    .replaceAll("\\s+", " ")
                    .replaceAll("[?!.,;:]+$", "")
                    .trim();
        }
    }

    @Autowired
    public PraharToolExecutor(@Autowired(required = false) SSRFProtectionService ssrfProtectionService,
                              @Autowired(required = false) RuleEngineService ruleEngineService,
                              @Autowired(required = false) URLScanRepository urlScanRepository,
                              @Autowired(required = false) UserRepository userRepository,
                              @Autowired(required = false) TransactionService transactionService,
                              @Autowired(required = false) FraudIncidentService fraudIncidentService,
                              @Autowired(required = false) TavilySearchService tavilySearchService) {
        this.ssrfProtectionService = ssrfProtectionService != null ? ssrfProtectionService : new SSRFProtectionService();
        this.ruleEngineService = ruleEngineService != null ? ruleEngineService : new RuleEngineService();
        this.urlScanRepository = urlScanRepository;
        this.userRepository = userRepository;
        this.transactionService = transactionService;
        this.fraudIncidentService = fraudIncidentService;
        this.tavilySearchService = tavilySearchService;
    }

    public boolean isToolAllowed(String toolName) {
        return toolName != null && ALLOWED_TOOLS.contains(toolName.trim().toLowerCase(Locale.ROOT));
    }

    public List<Map<String, Object>> getSupportedToolDefinitions() {
        List<Map<String, Object>> tools = new ArrayList<>();

        tools.add(functionSchema(
                "analyze_url",
                "Analyzes a suspicious URL or domain using Prahar's real-time heuristic rules and SSRF security validation.",
                Map.of("url", Map.of("type", "string", "description", "The full URL or domain to inspect")),
                List.of("url")
        ));

        tools.add(functionSchema(
                "explain_scan_result",
                "Retrieves verified scan findings, threat category, risk score, and technical details for an authorized Prahar scan ID.",
                Map.of("scan_id", Map.of("type", "integer", "description", "The numeric database ID of the scan to explain")),
                List.of("scan_id")
        ));

        tools.add(functionSchema(
                "search_threat_intelligence",
                "Searches live web threat intelligence, official advisories (RBI, NPCI, CERT-In), and reported scam campaigns using Tavily.",
                Map.of("query", Map.of("type", "string", "description", "The search query (e.g. suspicious domain, RBI advisory, or cyber threat)")),
                List.of("query")
        ));

        tools.add(functionSchema(
                "get_user_scan_history",
                "Retrieves the authenticated user's recent URL/message scan summaries.",
                Collections.emptyMap(),
                Collections.emptyList()
        ));

        tools.add(functionSchema(
                "get_transaction_summary",
                "Retrieves the authenticated user's personal financial transaction summary (inflows, outflows, flagged count).",
                Collections.emptyMap(),
                Collections.emptyList()
        ));

        tools.add(functionSchema(
                "get_user_incidents",
                "Retrieves the authenticated user's recent reported fraud incidents and statuses.",
                Collections.emptyMap(),
                Collections.emptyList()
        ));

        return tools;
    }

    public String executeTool(String fnName, String argsJson, ToolExecutionContext context) {
        Map<String, Object> result = new LinkedHashMap<>();
        String normalizedName = fnName != null ? fnName.trim().toLowerCase(Locale.ROOT) : "";

        if (!isToolAllowed(normalizedName)) {
            log.warn("Rejected unauthorized or unsupported AI tool invocation: '{}'", fnName);
            if (context != null) {
                context.getRejectedTools().add(normalizedName);
            }
            result.put("authorized", false);
            result.put("error", "Unauthorized or unsupported tool: " + SensitiveDataScrubber.scrub(fnName));
            return writeJsonSafe(result);
        }

        try {
            JsonNode args = objectMapper.readTree(argsJson != null && !argsJson.isBlank() ? argsJson : "{}");
            if (context != null) {
                context.getToolsExecuted().add(normalizedName);
            }

            return switch (normalizedName) {
                case "analyze_url" -> executeAnalyzeUrl(args);
                case "explain_scan_result" -> executeExplainScan(args, context);
                case "search_threat_intelligence" -> executeTavilySearch(args, context);
                case "get_user_scan_history" -> executeUserScanHistory(context);
                case "get_transaction_summary" -> executeTransactionSummary(context);
                case "get_user_incidents" -> executeUserIncidents(context);
                default -> {
                    result.put("error", "Unsupported tool");
                    yield writeJsonSafe(result);
                }
            };
        } catch (Exception e) {
            log.warn("AI tool execution error for {}: {}", normalizedName, e.getMessage());
            result.put("error", "Tool execution failed.");
            return writeJsonSafe(result);
        }
    }

    private String executeAnalyzeUrl(JsonNode args) {
        Map<String, Object> result = new LinkedHashMap<>();
        String url = args.path("url").asText("");
        if (url.isBlank()) {
            result.put("error", "URL parameter is missing or empty.");
            return writeJsonSafe(result);
        }
        try {
            ssrfProtectionService.validateUrl(url);
        } catch (SSRFSecurityException se) {
            result.put("error", "SSRF Security Violation: Target URL address is disallowed.");
            result.put("blocked", true);
            result.put("url", url);
            return writeJsonSafe(result);
        }
        String domain = UrlNormalizationUtil.extractDomain(url);
        RuleEngineService.RuleEvaluationResult eval = ruleEngineService.evaluateUrl(url, domain);
        result.put("url", url);
        result.put("domain", domain);
        result.put("riskScore", eval.getRiskScore());
        result.put("riskLevel", eval.getRiskLevel().name());
        result.put("threatCategory", eval.getThreatCategory().name());
        result.put("explanationSummary", eval.getExplanationSummary());
        if (eval.getIndicators() != null && !eval.getIndicators().isEmpty()) {
            List<String> indList = new ArrayList<>();
            for (ThreatIndicator ti : eval.getIndicators()) {
                indList.add(ti.getIndicatorName() + " (" + ti.getSeverity() + "): " + ti.getDescription());
            }
            result.put("indicators", indList);
        }
        return writeJsonSafe(result);
    }

    private String executeExplainScan(JsonNode args, ToolExecutionContext context) {
        Map<String, Object> result = new LinkedHashMap<>();
        long scanId = args.path("scan_id").asLong(-1);
        if (scanId <= 0) {
            result.put("error", "Invalid or missing scan_id.");
            return writeJsonSafe(result);
        }
        if (urlScanRepository == null) {
            result.put("error", "Scan repository is unavailable.");
            return writeJsonSafe(result);
        }

        Optional<URLScan> scanOpt = findScanSafely(scanId);
        if (scanOpt.isEmpty()) {
            result.put("error", "Scan ID #" + scanId + " not found.");
            return writeJsonSafe(result);
        }

        URLScan scan = scanOpt.get();
        Long currentUserId = context != null ? context.getCurrentUserId() : null;
        if (!isScanAccessible(scan, currentUserId)) {
            log.warn("Rejected unauthorized scan access via AI tool for scanId={}, userId={}", scanId, currentUserId);
            result.put("authorized", false);
            result.put("error", "Access denied for Scan ID #" + scanId + ".");
            return writeJsonSafe(result);
        }

        result.put("scanId", scan.getId());
        result.put("url", scan.getUrl());
        result.put("riskScore", scan.getRiskScore());
        result.put("riskLevel", scan.getRiskLevel() != null ? scan.getRiskLevel().name() : "UNKNOWN");
        result.put("threatCategory", scan.getThreatCategory() != null ? scan.getThreatCategory().name() : "UNKNOWN");
        if (scan.getDetection() != null) {
            result.put("summary", scan.getDetection().getExplanationSummary());
        }
        return writeJsonSafe(result);
    }

    private String executeTavilySearch(JsonNode args, ToolExecutionContext context) {
        Map<String, Object> result = new LinkedHashMap<>();
        String query = SensitiveDataScrubber.scrub(args.path("query").asText(""));
        if (query.isBlank()) {
            result.put("error", "Query parameter is missing or empty.");
            return writeJsonSafe(result);
        }
        if (tavilySearchService == null || !tavilySearchService.isConfigured()) {
            result.put("status", "unconfigured");
            result.put("message", "Live web threat search is unconfigured.");
            return writeJsonSafe(result);
        }

        if (context != null) {
            String alreadyFetched = context.findCachedSearchEvidence(query);
            if (alreadyFetched != null) {
                log.debug("Deduplicated same-turn Tavily tool search for normalized query '{}'", query);
                return alreadyFetched;
            }
            if (context.getToolSearchCount() >= 2) {
                result.put("status", "search_budget_reached");
                result.put("message", "Maximum live web searches per turn reached; synthesize from retrieved evidence.");
                return writeJsonSafe(result);
            }
            context.incrementToolSearchCount();
        }

        WebSearchResult searchResult = tavilySearchService.searchStructured(query, null, "general");
        if (searchResult.isSuccessWithFindings()) {
            String evidence = searchResult.toPromptEvidence();
            if (context != null) {
                context.getCitations().addAll(searchResult.getCitations());
                context.markWebSearchUsed();
                context.recordSearchEvidence(query, evidence);
            }
            return evidence;
        }
        result.put("status", searchResult.getStatus().name());
        if (searchResult.getErrorMessage() != null) {
            result.put("message", searchResult.getErrorMessage());
        }
        return writeJsonSafe(result);
    }

    private String executeUserScanHistory(ToolExecutionContext context) {
        Map<String, Object> result = new LinkedHashMap<>();
        Long userId = context != null ? context.getCurrentUserId() : null;
        if (userId == null) {
            result.put("authorized", false);
            result.put("error", "Authentication required to view personal scan history.");
            return writeJsonSafe(result);
        }
        if (userRepository == null || urlScanRepository == null) {
            result.put("error", "Scan history service unavailable.");
            return writeJsonSafe(result);
        }
        Optional<User> userOpt = userRepository.findById(userId);
        if (userOpt.isEmpty()) {
            result.put("error", "User account not found.");
            return writeJsonSafe(result);
        }
        List<URLScan> scans = urlScanRepository.findTop10ByUserOrderByCreatedAtDesc(userOpt.get());
        List<Map<String, Object>> items = new ArrayList<>();
        for (int i = 0; i < Math.min(5, scans.size()); i++) {
            URLScan s = scans.get(i);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("scanId", s.getId());
            row.put("url", s.getUrl());
            row.put("riskScore", s.getRiskScore());
            row.put("riskLevel", s.getRiskLevel() != null ? s.getRiskLevel().name() : "UNKNOWN");
            row.put("createdAt", s.getCreatedAt() != null ? s.getCreatedAt().toString() : null);
            items.add(row);
        }
        result.put("count", items.size());
        result.put("scans", items);
        return writeJsonSafe(result);
    }

    private String executeTransactionSummary(ToolExecutionContext context) {
        Map<String, Object> result = new LinkedHashMap<>();
        Long userId = context != null ? context.getCurrentUserId() : null;
        if (userId == null) {
            result.put("authorized", false);
            result.put("error", "Authentication required to access financial transaction summary.");
            return writeJsonSafe(result);
        }
        if (transactionService == null) {
            result.put("error", "Transaction service unavailable.");
            return writeJsonSafe(result);
        }
        TransactionSummaryDto summary = transactionService.getTransactionSummary(userId);
        result.put("totalInflows", summary.getTotalInflows() != null ? summary.getTotalInflows().toPlainString() : "0.00");
        result.put("totalOutflows", summary.getTotalOutflows() != null ? summary.getTotalOutflows().toPlainString() : "0.00");
        result.put("netCashFlow", summary.getNetCashFlow() != null ? summary.getNetCashFlow().toPlainString() : "0.00");
        result.put("needsReviewCount", summary.getNeedsReviewCount());
        result.put("flaggedCount", summary.getFlaggedCount());
        return writeJsonSafe(result);
    }

    private String executeUserIncidents(ToolExecutionContext context) {
        Map<String, Object> result = new LinkedHashMap<>();
        Long userId = context != null ? context.getCurrentUserId() : null;
        if (userId == null) {
            result.put("authorized", false);
            result.put("error", "Authentication required to access fraud incident records.");
            return writeJsonSafe(result);
        }
        if (fraudIncidentService == null) {
            result.put("error", "Incident service unavailable.");
            return writeJsonSafe(result);
        }
        Page<FraudIncidentDto> page = fraudIncidentService.getUserIncidents(userId, PageRequest.of(0, 5), null);
        List<Map<String, Object>> items = new ArrayList<>();
        for (FraudIncidentDto dto : page.getContent()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("incidentId", dto.getId());
            row.put("title", dto.getTitle());
            row.put("type", dto.getIncidentType() != null ? dto.getIncidentType().name() : null);
            row.put("severity", dto.getSeverity() != null ? dto.getSeverity().name() : null);
            row.put("status", dto.getStatus() != null ? dto.getStatus().name() : null);
            row.put("complaintReference", dto.getComplaintReference());
            items.add(row);
        }
        result.put("totalIncidents", page.getTotalElements());
        result.put("recentIncidents", items);
        return writeJsonSafe(result);
    }

    public Optional<URLScan> findScanSafely(long scanId) {
        if (urlScanRepository == null) return Optional.empty();
        Optional<URLScan> joined = urlScanRepository.findWithUserAndDetectionById(scanId);
        return joined.isPresent() ? joined : urlScanRepository.findById(scanId);
    }

    public static boolean isScanAccessible(URLScan scan, Long currentUserId) {
        if (scan == null) return false;
        User owner = scan.getUser();
        if (owner == null) {
            return true; // Public anonymous scan
        }
        return currentUserId != null && owner.getId().equals(currentUserId);
    }

    private Map<String, Object> functionSchema(String name, String description,
                                               Map<String, Object> properties, List<String> required) {
        Map<String, Object> fn = new LinkedHashMap<>();
        fn.put("name", name);
        fn.put("description", description);
        fn.put("parameters", Map.of(
                "type", "object",
                "properties", properties,
                "required", required
        ));
        return Map.of("type", "function", "function", fn);
    }

    private String writeJsonSafe(Map<String, Object> payload) {
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (Exception e) {
            return "{\"error\":\"Serialization error\"}";
        }
    }
}
