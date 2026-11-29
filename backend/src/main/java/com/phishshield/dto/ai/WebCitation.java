package com.phishshield.dto.ai;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Normalized, validated web search source citation returned to the frontend and Groq grounding context.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public class WebCitation {

    private String title;
    private String domain;
    private String url;
    private String summary;
    private Double score;
    private String publishedDate;

    public WebCitation() {}

    public WebCitation(String title, String domain, String url, String summary, Double score, String publishedDate) {
        this.title = title;
        this.domain = domain;
        this.url = url;
        this.summary = summary;
        this.score = score;
        this.publishedDate = publishedDate;
    }

    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }

    public String getDomain() { return domain; }
    public void setDomain(String domain) { this.domain = domain; }

    public String getUrl() { return url; }
    public void setUrl(String url) { this.url = url; }

    public String getSummary() { return summary; }
    public void setSummary(String summary) { this.summary = summary; }

    public Double getScore() { return score; }
    public void setScore(Double score) { this.score = score; }

    public String getPublishedDate() { return publishedDate; }
    public void setPublishedDate(String publishedDate) { this.publishedDate = publishedDate; }
}
