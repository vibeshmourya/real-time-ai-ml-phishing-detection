package com.phishshield.dto.ai;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

/**
 * Request payload DTO for Tavily Search API (POST https://api.tavily.com/search).
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public class TavilySearchRequest {

    private String query;

    @JsonProperty("search_depth")
    private String searchDepth;

    private String topic;

    @JsonProperty("max_results")
    private Integer maxResults;

    @JsonProperty("include_answer")
    private Boolean includeAnswer;

    @JsonProperty("include_images")
    private Boolean includeImages;

    @JsonProperty("include_raw_content")
    private Boolean includeRawContent;

    @JsonProperty("include_domains")
    private List<String> includeDomains;

    @JsonProperty("exclude_domains")
    private List<String> excludeDomains;

    public TavilySearchRequest() {}

    public TavilySearchRequest(String query, String searchDepth, String topic,
                               Integer maxResults, Boolean includeAnswer) {
        this.query = query;
        this.searchDepth = searchDepth;
        this.topic = topic;
        this.maxResults = maxResults;
        this.includeAnswer = includeAnswer;
        this.includeImages = false;
        this.includeRawContent = false;
    }

    public String getQuery() { return query; }
    public void setQuery(String query) { this.query = query; }

    public String getSearchDepth() { return searchDepth; }
    public void setSearchDepth(String searchDepth) { this.searchDepth = searchDepth; }

    public String getTopic() { return topic; }
    public void setTopic(String topic) { this.topic = topic; }

    public Integer getMaxResults() { return maxResults; }
    public void setMaxResults(Integer maxResults) { this.maxResults = maxResults; }

    public Boolean getIncludeAnswer() { return includeAnswer; }
    public void setIncludeAnswer(Boolean includeAnswer) { this.includeAnswer = includeAnswer; }

    public Boolean getIncludeImages() { return includeImages; }
    public void setIncludeImages(Boolean includeImages) { this.includeImages = includeImages; }

    public Boolean getIncludeRawContent() { return includeRawContent; }
    public void setIncludeRawContent(Boolean includeRawContent) { this.includeRawContent = includeRawContent; }

    public List<String> getIncludeDomains() { return includeDomains; }
    public void setIncludeDomains(List<String> includeDomains) { this.includeDomains = includeDomains; }

    public List<String> getExcludeDomains() { return excludeDomains; }
    public void setExcludeDomains(List<String> excludeDomains) { this.excludeDomains = excludeDomains; }
}
