package com.phishshield.dto.ai;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

/**
 * Response payload DTO for Tavily Search API (POST https://api.tavily.com/search).
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class TavilySearchResponse {

    private String query;
    private String answer;
    private List<ResultItem> results;

    @JsonProperty("response_time")
    private Double responseTime;

    public String getQuery() { return query; }
    public void setQuery(String query) { this.query = query; }

    public String getAnswer() { return answer; }
    public void setAnswer(String answer) { this.answer = answer; }

    public List<ResultItem> getResults() { return results; }
    public void setResults(List<ResultItem> results) { this.results = results; }

    public Double getResponseTime() { return responseTime; }
    public void setResponseTime(Double responseTime) { this.responseTime = responseTime; }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class ResultItem {
        private String title;
        private String url;
        private String content;
        private Double score;

        @JsonProperty("published_date")
        private String publishedDate;

        public String getTitle() { return title; }
        public void setTitle(String title) { this.title = title; }

        public String getUrl() { return url; }
        public void setUrl(String url) { this.url = url; }

        public String getContent() { return content; }
        public void setContent(String content) { this.content = content; }

        public Double getScore() { return score; }
        public void setScore(Double score) { this.score = score; }

        public String getPublishedDate() { return publishedDate; }
        public void setPublishedDate(String publishedDate) { this.publishedDate = publishedDate; }
    }
}
