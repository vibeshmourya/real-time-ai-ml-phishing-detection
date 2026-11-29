package com.phishshield.service.ai;

import com.phishshield.dto.ai.TavilySearchResponse;
import com.phishshield.dto.ai.WebCitation;
import org.springframework.stereotype.Component;

import java.net.InetAddress;
import java.net.URI;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Validates, filters, and normalizes raw Tavily search results into safe {@link WebCitation} records.
 * Rejects non-HTTP(S) schemes, internal/private network hosts, empty items, and duplicate URLs.
 */
@Component
public class TavilyResultNormalizer {

    private static final int MAX_SUMMARY_LENGTH = 400;
    private static final double MIN_RELEVANCE_SCORE = 0.15;
    private static final Pattern HTML_TAG_PATTERN = Pattern.compile("<[^>]*>");
    private static final Pattern CONTROL_CHAR_PATTERN = Pattern.compile("[\\p{Cntrl}\\u200B-\\u200D\\uFEFF&&[^\n\t]]");
    private static final Pattern PROMPT_DELIMITER_PATTERN = Pattern.compile(
            "(?i)(?:\\[(?:END\\s+)?WEB\\s+SEARCH\\s+EVIDENCE\\]|\\[(?:SYSTEM|ASSISTANT|USER|TOOL|INST|/INST)\\]|<\\|(?:im_start|im_end|system|assistant|user|endoftext)\\|>)"
    );

    public List<WebCitation> normalize(List<TavilySearchResponse.ResultItem> rawResults, int maxResults) {
        if (rawResults == null || rawResults.isEmpty()) {
            return Collections.emptyList();
        }

        List<WebCitation> normalized = new ArrayList<>();
        Set<String> seenUrls = new HashSet<>();
        int cap = Math.max(1, maxResults);

        for (TavilySearchResponse.ResultItem item : rawResults) {
            if (item == null) continue;
            if (item.getScore() != null && item.getScore() < MIN_RELEVANCE_SCORE) {
                continue;
            }

            String validUrl = validateAndKeepOriginalUrl(item.getUrl());
            if (validUrl == null || !seenUrls.add(validUrl)) {
                continue;
            }

            String cleanSummary = sanitizeText(item.getContent(), MAX_SUMMARY_LENGTH);
            String cleanTitle = sanitizeText(item.getTitle(), 180);
            if (cleanTitle.isEmpty() && cleanSummary.isEmpty()) {
                continue;
            }
            if (cleanTitle.isEmpty()) {
                cleanTitle = extractDomain(validUrl);
            }

            String domain = extractDomain(validUrl);
            normalized.add(new WebCitation(
                    cleanTitle,
                    domain,
                    validUrl,
                    cleanSummary,
                    item.getScore(),
                    sanitizeText(item.getPublishedDate(), 40)
            ));

            if (normalized.size() >= cap) {
                break;
            }
        }
        return normalized;
    }

    /**
     * Validates that a URL uses http/https, has a public host, and contains no embedded credentials.
     * Returns the original trimmed URL if valid, or null if unsafe/malformed.
     */
    public String validateAndKeepOriginalUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return null;
        }
        String trimmed = rawUrl.trim();
        try {
            URI uri = new URI(trimmed);
            String scheme = uri.getScheme();
            if (scheme == null || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))) {
                return null;
            }
            if (uri.getUserInfo() != null) {
                return null;
            }
            String host = uri.getHost();
            if (host == null || host.isBlank() || !isPublicHost(host)) {
                return null;
            }
            return trimmed;
        } catch (Exception e) {
            return null;
        }
    }

    public String extractDomain(String url) {
        try {
            String host = new URI(url).getHost();
            if (host == null) return "unknown";
            String lower = host.toLowerCase(Locale.ROOT);
            return lower.startsWith("www.") ? lower.substring(4) : lower;
        } catch (Exception e) {
            return "unknown";
        }
    }

    public String sanitizeText(String raw, int maxLength) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String stripped = HTML_TAG_PATTERN.matcher(raw).replaceAll(" ");
        stripped = PROMPT_DELIMITER_PATTERN.matcher(stripped).replaceAll(" ");
        stripped = CONTROL_CHAR_PATTERN.matcher(stripped).replaceAll(" ");
        stripped = stripped.replaceAll("\\s+", " ").trim();
        if (stripped.length() > maxLength) {
            return stripped.substring(0, Math.max(0, maxLength - 3)) + "...";
        }
        return stripped;
    }

    private boolean isPublicHost(String host) {
        String lower = host.toLowerCase(Locale.ROOT);
        if (lower.equals("localhost") || lower.endsWith(".localhost")
                || lower.endsWith(".local") || lower.endsWith(".internal")
                || lower.equals("0.0.0.0") || lower.equals("::1")) {
            return false;
        }
        // Reject literal private/loopback/link-local IPv4 addresses without forcing DNS lookup on every test URL
        if (lower.startsWith("127.") || lower.startsWith("10.")
                || lower.startsWith("192.168.") || lower.startsWith("169.254.")) {
            return false;
        }
        if (lower.matches("^172\\.(1[6-9]|2[0-9]|3[0-1])\\..*")) {
            return false;
        }
        if (lower.matches("^\\d+\\.\\d+\\.\\d+\\.\\d+$")) {
            try {
                InetAddress addr = InetAddress.getByName(lower);
                return !addr.isLoopbackAddress() && !addr.isSiteLocalAddress()
                        && !addr.isLinkLocalAddress() && !addr.isAnyLocalAddress();
            } catch (Exception e) {
                return false;
            }
        }
        return lower.contains(".");
    }
}
