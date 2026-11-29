package com.phishshield.service.ai;

import com.phishshield.dto.ai.WebCitation;
import com.phishshield.dto.ai.WebSearchResult;
import com.phishshield.dto.request.ChatRequest;
import com.phishshield.dto.response.ChatResponse;
import com.phishshield.nlp.DialogueContext;
import com.phishshield.nlp.IntentClassifier;
import com.phishshield.service.TavilySearchService;
import com.phishshield.util.SecurityUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.*;

/**
 * Central AI orchestration layer connecting Groq reasoning, Tavily web search,
 * NLP intent/context tracking, and allowlisted Prahar internal tools.
 */
@Service
public class AskPraharOrchestrator {

    private static final Logger log = LoggerFactory.getLogger(AskPraharOrchestrator.class);

    private final PraharToolExecutor toolExecutor;
    private final TavilySearchService tavilySearchService;
    private final ProviderFallbackManager fallbackManager;

    public AskPraharOrchestrator(PraharToolExecutor toolExecutor,
                                 TavilySearchService tavilySearchService) {
        this(toolExecutor, tavilySearchService, new ProviderFallbackManager());
    }

    @Autowired
    public AskPraharOrchestrator(@Autowired(required = false) PraharToolExecutor toolExecutor,
                                 @Autowired(required = false) TavilySearchService tavilySearchService,
                                 @Autowired(required = false) ProviderFallbackManager fallbackManager) {
        this.toolExecutor = toolExecutor;
        this.tavilySearchService = tavilySearchService;
        this.fallbackManager = fallbackManager != null ? fallbackManager : new ProviderFallbackManager();
    }

    /**
     * Carries sanitized Tavily search citations and search notice alongside an LLM failure
     * so fallback handling preserves live web evidence (Scenario 2).
     */
    public static class OrchestratedProviderException extends RuntimeException {
        private final List<WebCitation> retrievedCitations;
        private final boolean webSearchUsed;
        private final String searchNotice;

        public OrchestratedProviderException(Throwable cause,
                                             List<WebCitation> retrievedCitations,
                                             boolean webSearchUsed,
                                             String searchNotice) {
            super(cause != null ? cause.getMessage() : "LLM provider execution failed", cause);
            this.retrievedCitations = retrievedCitations != null ? retrievedCitations : Collections.emptyList();
            this.webSearchUsed = webSearchUsed;
            this.searchNotice = searchNotice;
        }

        public List<WebCitation> getRetrievedCitations() { return retrievedCitations; }
        public boolean isWebSearchUsed() { return webSearchUsed; }
        public String getSearchNotice() { return searchNotice; }
    }

    public ChatResponse orchestrateLiveResponse(ChatRequest request,
                                              String sanitizedMessage,
                                              IntentClassifier.ClassificationResult classification,
                                              DialogueContext context,
                                              String baseSystemPrompt,
                                              LLMProvider llmProvider,
                                              Integer maxTokensOverride,
                                              List<String> followUpSuggestions) {
        Long currentUserId = SecurityUtils.getCurrentUserId().orElse(null);
        PraharToolExecutor.ToolExecutionContext execContext = new PraharToolExecutor.ToolExecutionContext(currentUserId);

        boolean webSearchUsed = false;
        String searchNotice = null;
        StringBuilder enrichedSystemPrompt = new StringBuilder(baseSystemPrompt);

        boolean hasScanCtx = request.getScanId() != null
                || (request.getScanUrl() != null && !request.getScanUrl().isBlank());

        // 1. Intelligent Tavily pre-search decision when live web grounding is needed
        if (tavilySearchService != null) {
            TavilySearchPlanner.SearchPlan searchPlan = tavilySearchService.planSearch(
                    sanitizedMessage, classification.getIntent(), hasScanCtx);
            if (searchPlan.isRequired()) {
                if (tavilySearchService.isConfigured()) {
                    WebSearchResult searchResult = tavilySearchService.searchStructured(
                            searchPlan.getSearchQuery(), null, searchPlan.getTopic());
                    if (searchResult.isSuccessWithFindings()) {
                        webSearchUsed = true;
                        execContext.getCitations().addAll(searchResult.getCitations());
                        String evidence = searchResult.toPromptEvidence();
                        execContext.recordSearchEvidence(searchPlan.getSearchQuery(), evidence);
                        enrichedSystemPrompt
                                .append("\n\n")
                                .append(evidence)
                                .append("\n\nWeb Grounding Directive: Use the verified sources above for current facts, clearly distinguish retrieved web information from general AI knowledge, and never fabricate source URLs.");
                    } else if (searchResult.getStatus() != WebSearchResult.Status.EMPTY_RESULTS) {
                        searchNotice = fallbackManager.buildTavilyUnavailableNotice(searchResult);
                    }
                } else {
                    searchNotice = "Live web search is not configured; answering from Prahar general knowledge.";
                }
            }
        }

        // 2. Groq AI Reasoning, Planning & Backend-Validated Allowlisted Tool Execution
        List<Map<String, Object>> tools = toolExecutor != null
                ? toolExecutor.getSupportedToolDefinitions()
                : Collections.emptyList();

        LLMProvider.ToolExecutor callback = (fnName, argsJson) -> {
            if (toolExecutor == null) {
                return "{\"error\":\"Tool executor unavailable\"}";
            }
            return toolExecutor.executeTool(fnName, argsJson, execContext);
        };

        String cleanReply;
        try {
            String assistantReply = llmProvider.generateReply(
                    enrichedSystemPrompt.toString(),
                    request.getConversationHistory(),
                    sanitizedMessage,
                    tools,
                    callback,
                    maxTokensOverride
            );

            // 3. Response Validation & Citation Metadata Assembly
            cleanReply = assistantReply != null ? assistantReply.trim() : "";
            if (cleanReply.isEmpty()) {
                throw new IllegalStateException("Orchestrated AI reply was empty.");
            }
        } catch (Exception ex) {
            throw new OrchestratedProviderException(
                    ex,
                    fallbackManager.deduplicateCitations(execContext.getCitations()),
                    webSearchUsed || execContext.isWebSearchUsed(),
                    searchNotice
            );
        }

        boolean anyWebSearch = webSearchUsed || execContext.isWebSearchUsed();
        ChatResponse response = new ChatResponse(cleanReply, true, llmProvider.getProviderName(), followUpSuggestions);
        response.setActionChecklist(Collections.emptyList());
        response.setWebSearchUsed(anyWebSearch);
        response.setFallbackUsed(false);

        List<WebCitation> deduped = fallbackManager.deduplicateCitations(execContext.getCitations());
        if (!deduped.isEmpty()) {
            response.setCitations(deduped);
            response.setSourcesCount(deduped.size());
        } else {
            response.setSourcesCount(0);
        }
        if (searchNotice != null) {
            response.setSearchNotice(searchNotice);
        }

        if (!execContext.getRejectedTools().isEmpty()) {
            log.warn("Orchestrator blocked {} unauthorized tool call(s): {}",
                    execContext.getRejectedTools().size(), execContext.getRejectedTools());
        }

        return response;
    }

    /**
     * Executes optional Tavily search when the primary LLM provider is unconfigured
     * so current-info queries can still attach verified web sources in fallback mode.
     */
    public String runWebSearchFallback(ChatRequest request,
                                       String sanitizedMessage,
                                       IntentClassifier.ClassificationResult classification,
                                       List<WebCitation> outCitations) {
        if (tavilySearchService == null || !tavilySearchService.isConfigured()) {
            return null;
        }
        boolean hasScanCtx = request.getScanId() != null
                || (request.getScanUrl() != null && !request.getScanUrl().isBlank());
        TavilySearchPlanner.SearchPlan searchPlan = tavilySearchService.planSearch(
                sanitizedMessage, classification.getIntent(), hasScanCtx);
        if (!searchPlan.isRequired()) {
            return null;
        }
        WebSearchResult searchResult = tavilySearchService.searchStructured(
                searchPlan.getSearchQuery(), null, searchPlan.getTopic());
        if (searchResult.isSuccessWithFindings() && outCitations != null) {
            outCitations.addAll(searchResult.getCitations());
            return null;
        }
        if (searchResult.getStatus() != WebSearchResult.Status.EMPTY_RESULTS) {
            return fallbackManager.buildTavilyUnavailableNotice(searchResult);
        }
        return null;
    }
}
