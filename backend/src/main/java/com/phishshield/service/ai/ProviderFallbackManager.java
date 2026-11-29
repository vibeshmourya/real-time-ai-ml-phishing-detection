package com.phishshield.service.ai;

import com.phishshield.dto.ai.WebCitation;
import com.phishshield.dto.ai.WebSearchResult;
import com.phishshield.dto.response.ChatResponse;
import com.phishshield.exception.LLMProviderException;
import com.phishshield.service.TavilySearchService;
import org.springframework.stereotype.Service;

import java.util.*;

/**
 * Coordinates multi-tier fallback behavior and unified health diagnostics
 * across Groq (LLM), Tavily (live web search), and Prahar's domain NLP safety engine.
 */
@Service
public class ProviderFallbackManager {

    private static final int MAX_FALLBACK_CITATIONS = 5;

    public List<WebCitation> deduplicateCitations(List<WebCitation> raw) {
        if (raw == null || raw.isEmpty()) {
            return Collections.emptyList();
        }
        Map<String, WebCitation> unique = new LinkedHashMap<>();
        for (WebCitation citation : raw) {
            if (citation != null && citation.getUrl() != null && !citation.getUrl().isBlank()) {
                unique.putIfAbsent(citation.getUrl(), citation);
            }
        }
        return new ArrayList<>(unique.values());
    }

    public String buildTavilyUnavailableNotice(WebSearchResult searchResult) {
        if (searchResult == null) {
            return "Live web search via Tavily was unavailable; answering from Prahar knowledge.";
        }
        return switch (searchResult.getStatus()) {
            case UNCONFIGURED -> "Live web search is not configured; answering from Prahar knowledge.";
            case RATE_LIMITED -> "Live web search rate limit reached; answering from Prahar knowledge.";
            case TIMEOUT -> "Live web search timed out; answering from Prahar knowledge.";
            case UNAUTHORIZED -> "Live web search credentials are invalid; answering from Prahar knowledge.";
            default -> "Live web search via Tavily was unavailable ("
                    + searchResult.getStatus().name() + "); answering from Prahar knowledge.";
        };
    }

    public String formatUserFriendlyFallbackReason(Throwable error) {
        if (error instanceof AskPraharOrchestrator.OrchestratedProviderException orch && orch.getCause() != null) {
            error = orch.getCause();
        }
        if (error instanceof LLMProviderException llmEx) {
            return switch (llmEx.getCategory()) {
                case MISSING_CREDENTIALS, UNAUTHORIZED ->
                        "External AI credentials are missing or invalid. Operating with verified Prahar cyber safety guidance.";
                case RATE_LIMITED ->
                        "External AI rate limit or daily quota was reached. Showing verified Prahar guidance.";
                case TIMEOUT ->
                        "External AI provider timed out. Showing verified Prahar guidance.";
                case NETWORK_ERROR, MODEL_UNAVAILABLE, MALFORMED_RESPONSE, EMPTY_RESPONSE, PROVIDER_ERROR ->
                        "External AI provider is temporarily unavailable. Showing verified Prahar guidance.";
            };
        }
        return "External AI provider is temporarily unavailable. Showing verified Prahar guidance.";
    }

    public String sanitizeTechnicalReason(Throwable error) {
        if (error instanceof AskPraharOrchestrator.OrchestratedProviderException orch && orch.getCause() != null) {
            error = orch.getCause();
        }
        return LLMProviderException.sanitizeMessage(error != null ? error.getMessage() : null);
    }

    public void enrichFallbackResponse(ChatResponse fallback,
                                       List<WebCitation> retrievedCitations,
                                       String searchNotice,
                                       String fallbackReason) {
        if (fallback == null) {
            return;
        }
        fallback.setLiveAi(false);
        fallback.setFallbackUsed(true);
        fallback.setFallbackReason(fallbackReason);

        List<WebCitation> deduped = deduplicateCitations(retrievedCitations);
        if (!deduped.isEmpty()) {
            List<WebCitation> capped = deduped.size() > MAX_FALLBACK_CITATIONS
                    ? deduped.subList(0, MAX_FALLBACK_CITATIONS)
                    : deduped;
            fallback.setWebSearchUsed(true);
            fallback.setCitations(new ArrayList<>(capped));
            fallback.setSourcesCount(capped.size());
            fallback.setReply(appendWebFindingsSection(fallback.getReply(), capped));
        } else {
            fallback.setWebSearchUsed(false);
            fallback.setSourcesCount(0);
        }

        if (searchNotice != null && !searchNotice.isBlank()) {
            fallback.setSearchNotice(searchNotice);
        }
    }

    public Map<String, Object> buildUnifiedDiagnostics(Map<String, Object> groqDiag,
                                                       TavilySearchService tavilyService,
                                                       boolean fallbackEnabled) {
        Map<String, Object> unified = new LinkedHashMap<>();
        if (groqDiag != null) {
            unified.putAll(groqDiag);
        }

        boolean groqConfigured = Boolean.TRUE.equals(unified.get("configured"));
        String groqStatus = String.valueOf(unified.getOrDefault("status", "UNKNOWN"));
        boolean groqHealthy = groqConfigured && !"PROVIDER_ERROR".equalsIgnoreCase(groqStatus);

        Map<String, Object> tavilyDiag = tavilyService != null
                ? tavilyService.getDiagnostics()
                : Map.of("configured", false, "enabled", false, "hasApiKey", false, "status", "UNCONFIGURED");

        boolean tavilyConfigured = Boolean.TRUE.equals(tavilyDiag.get("configured"));
        String tavilyStatus = String.valueOf(tavilyDiag.getOrDefault("status", "UNCONFIGURED"));
        boolean tavilyHealthy = tavilyConfigured
                && ("AVAILABLE".equalsIgnoreCase(tavilyStatus) || "CONFIGURED_NOT_TESTED".equalsIgnoreCase(tavilyStatus));

        String overallHealth;
        if (groqHealthy && tavilyHealthy) {
            overallHealth = "HEALTHY";
        } else if (groqHealthy) {
            overallHealth = "DEGRADED_WEB_SEARCH_UNAVAILABLE";
        } else if (tavilyHealthy) {
            overallHealth = "DEGRADED_LLM_UNAVAILABLE";
        } else {
            overallHealth = "FALLBACK_NLP_ONLY";
        }

        unified.put("fallbackEnabled", fallbackEnabled);
        unified.put("degradedMode", !groqHealthy || !tavilyHealthy);
        unified.put("overallHealth", overallHealth);
        unified.put("tavily", tavilyDiag);
        return unified;
    }

    private String appendWebFindingsSection(String currentReply, List<WebCitation> citations) {
        StringBuilder sb = new StringBuilder(currentReply != null ? currentReply.trim() : "");
        if (!sb.isEmpty()) {
            sb.append("\n\n");
        }
        sb.append("### Verified Web Sources (Tavily Live Search)\n");
        sb.append("Live web verification succeeded while AI synthesis was unavailable. Relevant retrieved references:\n");
        for (WebCitation citation : citations) {
            sb.append("- **").append(safeText(citation.getTitle())).append("**");
            if (citation.getDomain() != null && !citation.getDomain().isBlank()) {
                sb.append(" (").append(citation.getDomain()).append(")");
            }
            sb.append(": ").append(citation.getUrl());
            if (citation.getSummary() != null && !citation.getSummary().isBlank()) {
                sb.append(" — ").append(citation.getSummary());
            }
            sb.append("\n");
        }
        return sb.toString().trim();
    }

    private String safeText(String value) {
        return (value != null && !value.isBlank()) ? value.trim() : "Official Source";
    }
}
