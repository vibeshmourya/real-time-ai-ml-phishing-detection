# PRAHAR AI — GROQ API & TAVILY THREAT INTELLIGENCE INTEGRATION GUIDE

## 1. Executive Summary

This document details the configuration and architecture of the Prahar Cybersecurity & Fraud Safety Assistant AI integration with:
1. **Groq API** (`https://api.groq.com/openai/v1/chat/completions`): Ultra-low latency LPU inference using **`openai/gpt-oss-120b`** (with automatic model fallback to **`qwen/qwen3.8-27b`** and **`llama-3.3-70b-versatile`**).
2. **Tavily AI Search API** (`PRAHAR_API_KEY` / `https://api.tavily.com/search`): Real-time web threat intelligence, scam campaign verification, and cyber fraud advisory lookups via function calling.

Prahar combines high-speed conversational AI with real-time web intelligence and deterministic safety rule fallbacks to deliver accurate, context-aware cybersecurity guidance, incident triage, and educational explanations with sub-second latency.

---

## 2. Architecture Overview

```
                      +-----------------------------+
                      |   React Web Frontend        |
                      |  (PraharChatbot.jsx /       |
                      |   ChatAssistantPage.jsx)    |
                      +--------------+--------------+
                                     |
                                     | POST /api/chat
                                     v
                      +-----------------------------+
                      |       ChatController        |
                      |  (User auth, session store) |
                      +--------------+--------------+
                                     |
                                     v
                      +-----------------------------+
                      |        ChatService          |
                      | (Context, Entity Extraction)|
                      +--------------+--------------+
                                     |
                         +-----------+-----------+
                         |                       |
                         v                       v
               +-------------------+   +--------------------+
               | IntentClassifier  |   |    GroqService     |
               | (Educational vs   |   | (LPU Inference /   |
               | Incident Priority)|   |  OpenAI Chat API)  |
               +-------------------+   +---------+----------+
                                                 |
                                                 v
                                       +--------------------+
                                       |  Tool Execution    |
                                       | - analyze_url      |
                                       | - explain_scan     |
                                       | - search_threat_   |
                                       |   intelligence     |
                                       |  (TavilySearchSvc) |
                                       +--------------------+
```

### Complete Message Flow:
1. **User Turn**: User sends arbitrary natural language question or incident description.
2. **Entity Extraction & Dialogue Context**: `EntityExtractor` detects monetary amounts, payment channels, link clicks, credential disclosures; `DialogueContext` reconstructs the last 8-10 turns.
3. **Intent Classification**: `IntentClassifier` determines whether the input is an educational inquiry (e.g., definitions, comparisons, best practices) or an active incident report (clicks, password disclosure, OTP theft, lost phone).
4. **AI Generation & Tool Execution**:
   - If Groq is enabled and configured with `GROQ_API_KEY`: calls Groq chat completion API with `openai/gpt-oss-120b`.
   - If Groq requests tool execution (`search_threat_intelligence`, `analyze_url`, `explain_scan_result`), Prahar executes tools server-side:
     - `search_threat_intelligence`: queries Tavily Search API (`PRAHAR_API_KEY`) for live scam reports, phishing campaigns, and advisory links with 30-minute in-memory caching.
     - `analyze_url`: evaluates URLs via `SSRFProtectionService` and `RuleEngineService`.
     - Tool findings are formatted with tool name (`name: "search_threat_intelligence"`) to satisfy Groq Harmony schema requirements and returned to Groq for conversational synthesis.
   - If Groq is unavailable, unconfigured, or errors out: transparently degrades to Prahar's verified deterministic rule engine (`groq_fallback` / `groq_unconfigured`) without crashing.
5. **Response**: Sanitized answer and relevant follow-up suggestion chips delivered to frontend.

---

## 3. Component Details

### Groq Service (`GroqService.java`):
- **Primary Model**: `openai/gpt-oss-120b` (120B parameter model with tool calling and reasoning support).
- **Auto Model Fallback**: If requested model returns 404 or `model_not_found`, automatically cascades to `qwen/qwen3.8-27b`.
- **Endpoint**: `https://api.groq.com/openai/v1/chat/completions`.
- **Bounded Context**: Automatically buffers the last 8 turns of conversation history to preserve conversational context within optimal token limits.
- **Harmony Tool Calling**: Emits properly structured assistant and tool messages with `"name"` attributes.
- **Secret Scrubbing**: `GroqService.sanitizeError()` scrubs API keys (`gsk_*`, `tvly-*`), bearer tokens, and secrets from error traces before logging or displaying.
- **Connectivity Probe**: `/api/chat/status?probe=true` executes a lightweight ping to verify Groq end-to-end reachability.

### Tavily Threat Intelligence Service (`TavilySearchService.java`):
- **API Key**: `PRAHAR_API_KEY` (also accepts `TAVILY_API_KEY`).
- **Endpoint**: `https://api.tavily.com/search`.
- **In-Memory Cache**: 30-minute TTL/LRU query cache to eliminate duplicate web searches and minimize API consumption.
- **Domain Focus**: Prioritizes verified cybersecurity domains (`cert-in.org.in`, `cybercrime.gov.in`, `rbi.org.in`, `cisa.gov`).
- **Resilience**: Returns clean fallback messages if network or rate limit errors occur without throwing unhandled exceptions.

---

## 4. Configuration & Environment Variables

### Backend Configuration (`application.yml`):
```yaml
app:
  ai:
    provider: ${AI_PROVIDER:${GROQ_PROVIDER:groq}}
    api-key: ${GROQ_API_KEY:${AI_API_KEY:}}
    api-url: ${GROQ_API_URL:${AI_API_URL:}}
    model: ${GROQ_MODEL:${AI_MODEL:openai/gpt-oss-120b}}
    timeout-ms: ${AI_TIMEOUT_MS:${GROQ_TIMEOUT_MS:15000}}
    fallback-enabled: ${AI_FALLBACK_ENABLED:true}
    enabled: ${GROQ_ENABLED:true}
  tavily:
    api-key: ${PRAHAR_API_KEY:${TAVILY_API_KEY:}}
    api-url: ${PRAHAR_API_URL:${TAVILY_API_URL:https://api.tavily.com/search}}
    timeout-ms: ${TAVILY_TIMEOUT_MS:8000}
```

### Environment Variables (`.env`):
```bash
# Prahar AI Chatbot & Groq Provider Settings
AI_PROVIDER=groq
GROQ_API_KEY=gsk_your_groq_api_key_here
GROQ_MODEL=openai/gpt-oss-120b
GROQ_ENABLED=true
AI_FALLBACK_ENABLED=true
AI_TIMEOUT_MS=15000

# Prahar Threat Intelligence & Live Web Search (Tavily API)
PRAHAR_API_KEY=tvly-your_tavily_api_key_here
```

---

## 5. Security & Isolation Directives

1. **Backend-Only Secrets**: `GROQ_API_KEY` and `PRAHAR_API_KEY` are loaded exclusively into memory by Spring Boot backend. They are never rendered into JavaScript bundles, HTML headers, or API responses.
2. **Strict SSRF Isolation**: When Groq invokes `analyze_url`, URLs are validated against `SSRFProtectionService` to reject private/loopback IP addresses (`127.0.0.1`, `10.0.0.0/8`, `192.168.0.0/16`, AWS/Cloud metadata IPs `169.254.169.254`).
3. **Data Privacy**: The system prompt strictly prohibits the assistant from requesting or retaining passwords, OTPs, UPI PINs, CVVs, or full bank account numbers.
4. **Per-User Session Isolation**: Chat history is segregated by `conversationId` and authenticated `userId`. Conversation state from one user never leaks into another session.

---

## 6. Indian Cybersecurity & Escalation Integration

For financial cyber fraud in India, Prahar incorporates official containment workflows:
- **National Cyber Crime Helpline (1930)**: Directs users to dial 1930 immediately within the **Golden Hour** (2–3 hours) to trigger the Citizen Financial Cyber Fraud Reporting and Management System (CFCFRMS) to freeze funds in transit.
- **National Cyber Crime Reporting Portal**: Directs users to file complaints at `https://cybercrime.gov.in/`.
- **CEIR Portal (`ceir.gov.in`)**: Guides users who lost their phone to block device IMEI and block SIM through telecom operators.
- **RBI 3-Day Zero Liability**: Notifies users of Reserve Bank of India protections if unauthorized electronic banking fraud is reported to the bank within 3 working days.
