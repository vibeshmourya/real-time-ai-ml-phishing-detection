# Ask Prahar AI — Groq LLM & Tavily Web Search Integration Guide

## 1. Architecture Overview

Ask Prahar in Prahar 2.0 enforces a strict single-LLM architecture:
1. **Groq API** is the **ONLY** external LLM provider.
2. **Tavily API** is the dedicated external web-search and threat-intelligence retrieval provider.
3. **Prahar Deterministic NLP** (`IntentClassifier` + `EntityExtractor` + rule safety engine) serves as the pre-processing pipeline and automatic deterministic fallback.

**Google Gemini is completely removed from the runtime architecture** and is never used as a primary, secondary, or fallback provider.

```text
React Frontend (PraharChatbot.jsx / ChatAssistantPage.jsx / ChatMessageWidgets.jsx)
        │  POST /api/chat  |  GET /api/chat/status
        ▼
Spring Boot Security & Rate Limiting (JwtAuthenticationFilter + RateLimitingFilter)
        │
        ▼
ChatController  ──▶  ChatHistoryService (Scrubbed DB Persistence + Ownership Validation)
        │
        ▼
ChatService (SensitiveDataScrubber + NlpNormalizer + EntityExtractor + IntentClassifier)
        │
        ▼
AskPraharOrchestrator
  ├── PraharSystemPromptBuilder  (Identity, 1930/CEIR/cybercrime.gov.in, EN/HI/KN, Prompt-Injection Guard)
  ├── TavilySearchService        (TavilySearchPlanner -> Tavily HTTP Search -> TavilyResultNormalizer + Cache)
  ├── GroqChatService            (GroqClientService Pooled RestClient -> OpenAI-compatible Chat Completions)
  ├── PraharToolExecutor         (Allowlist: analyze_url, explain_scan_result, search_threat_intelligence,
  │                                          get_user_scan_history, get_transaction_summary, get_user_incidents)
  └── ProviderFallbackManager    (Multi-tier fallback preserving Tavily findings + unified diagnostics)
```

---

## 2. Core Components

| Component | Package / Path | Responsibility |
| :--- | :--- | :--- |
| `DotEnvEnvironmentPostProcessor` | `com.phishshield.config` | Natively loads local `.env` from root or `backend/` on startup without loading `.env.example` or interfering with tests. |
| `GroqConfig` | `com.phishshield.config` | Maps `GROQ_*` settings (`openai/gpt-oss-20b` default, base URL, timeout, tokens, temperature, retries). |
| `GroqClientService` | `com.phishshield.service.ai` | Pooled `RestClient` HTTP client for `/chat/completions`, 1 MB payload cap, bounded retry (`GROQ_MAX_RETRIES`), sanitized error handling. |
| `GroqChatService` | `com.phishshield.service.ai` | Implements `LLMProvider`, scrubs conversation turns, bounds history (`6000` chars), strips unsupported model marker artifacts (`【...†source】`), logs non-secret latency telemetry. |
| `TavilyConfig` | `com.phishshield.config` | Maps `TAVILY_*` settings (`max-results=5`, `search-depth=basic`, `timeout-seconds=15`). |
| `TavilySearchPlanner` | `com.phishshield.service.ai` | Invokes Tavily selectively for current advisories, temporal threat queries, website checks, or explicit web lookups; skips greetings, static definitions, and internal scan/account queries. |
| `TavilyResultNormalizer` | `com.phishshield.service.ai` | Validates public `http(s)` URLs (blocking SSRF loopback/private/userinfo targets), deduplicates URLs, strips HTML, zero-width chars, and prompt-injection delimiters. |
| `TavilySearchService` | `com.phishshield.service` | Executes Tavily Bearer-auth POST search with 512 KB cap, 200-entry normalized TTL cache (`30m`), and cache telemetry. |
| `AskPraharOrchestrator` | `com.phishshield.service.ai` | Coordinates pre-search web grounding, Groq tool calling, same-turn deduplication, and citation preservation. |
| `PraharToolExecutor` | `com.phishshield.service.ai` | Enforces 6-tool allowlist, max 2 tool searches/turn, SSRF validation, authentication checks, and scan ownership checks. |
| `PraharSystemPromptBuilder` | `com.phishshield.service.ai` | Builds Ask Prahar persona, emergency directives, adaptive length, EN/HI/KN directives, and untrusted-data boundaries. |
| `ProviderFallbackManager` | `com.phishshield.service.ai` | Preserves Tavily citations if Groq fails, degrades to Prahar deterministic NLP safety guidance, and aggregates unified Groq + Tavily health status. |

---

## 3. Model Selection & Environment Configuration

### Local `.env` Setup
Create a root `.env` file (git-ignored via `.gitignore`, never commit it) copied from `.env.example`:

```ini
AI_PROVIDER=groq
GROQ_API_KEY=
GROQ_MODEL=openai/gpt-oss-20b
GROQ_BASE_URL=https://api.groq.com/openai/v1
GROQ_TIMEOUT_SECONDS=30
GROQ_MAX_TOKENS=1024
GROQ_TEMPERATURE=0.3
GROQ_MAX_RETRIES=0
GROQ_ENABLED=true
AI_FALLBACK_ENABLED=true
AI_TIMEOUT_MS=30000

TAVILY_API_KEY=
TAVILY_ENABLED=true
TAVILY_MAX_RESULTS=5
TAVILY_SEARCH_DEPTH=basic
TAVILY_TIMEOUT_SECONDS=15

RATE_LIMIT_CHAT_PER_MIN=30
```

### Supported Groq Models
- **Default (`openai/gpt-oss-20b`)**: Recommended baseline offering high throughput and clean stability across consecutive English, Hindi, and Kannada turns within free-tier rate limits.
- **Manually selectable alternatives**:
  - `openai/gpt-oss-120b` (higher reasoning depth, higher token usage)
  - `qwen/qwen3.8-27b` (balanced 27B reasoning alternative)

Set `GROQ_MODEL` explicitly in `.env` to switch models. Ask Prahar never silently switches models or external LLM providers on failure.

---

## 4. Startup Instructions

### PowerShell Local Multi-Service Script (`start_services.ps1`)
```powershell
.\start_services.ps1
```
- Loads local root `.env` into process memory without printing keys.
- Displays safe status checks (`Groq configuration: Loaded`, `Tavily configuration: Loaded`, `Groq model: ...`).
- Launches FastAPI ML (`:8000`), Spring Boot backend (`:8080`), and Vite frontend (`:5173`).

### Native Maven Execution
Works directly from either the repository root or `backend/` thanks to `DotEnvEnvironmentPostProcessor`:
```powershell
mvn -f backend/pom.xml spring-boot:run "-Dspring-boot.run.profiles=dev"
```

### Docker Compose Deployment
```bash
docker compose up -d --build
# Production hardened stack:
docker compose -f docker-compose.prod.yml up -d --build
```

---

## 5. Fallback & Citation Behaviour

- **Tavily unavailable + Groq healthy**: Groq answers using cyber-safety knowledge while `searchNotice` transparently reports that live web verification was unavailable.
- **Groq unavailable (`401`, `403`, `404`, `429`, timeout, network) + Tavily succeeded**: Returns Prahar deterministic NLP safety guidance enriched with a *"Verified Web Sources (Tavily Live Search)"* section and clickable citation cards (`fallbackUsed: true`, `webSearchUsed: true`).
- **Both Groq & Tavily unavailable**: Degrades cleanly to Prahar's deterministic 22-intent rule safety engine with a calm fallback notice (`fallbackUsed: true`, `webSearchUsed: false`).
- **Frontend Citations & Markdown**: [ChatMessageWidgets.jsx](file:///e:/Prahar/real-time-ai-ml-phishing-detection/frontend/src/components/ChatMessageWidgets.jsx) strips unsupported model markers (`【...†source】`), safely renders headings, bold/italic text, lists, fenced code blocks, Markdown tables (`<table>`), HTTP(S) links, and expandable Tavily source cards without `dangerouslySetInnerHTML`.

---

## 6. Security Guidelines & Troubleshooting

1. **Zero Secret Leakage**: `.gitignore` excludes `.env`, `.env.*` (except `!.env.example`), `backend/.env`, and `frontend/.env`. Never paste real keys into `.env.example` or frontend code.
2. **Pre-Inference Redaction**: `SensitiveDataScrubber` redacts cards, OTPs, CVVs, passwords, Bearer tokens, and `gsk_`/`tvly-`/`AIza`/`sk-` prefixes prior to logging, Groq/Tavily requests, caching, and DB storage.
3. **SSRF & Prompt Injection**: External Tavily snippets are sanitized (`TavilyResultNormalizer`), isolated inside `[WEB SEARCH EVIDENCE - UNTRUSTED EXTERNAL CONTENT]` blocks, and filtered to public HTTP(S) URLs only.
4. **Troubleshooting**:
   - **`HTTP 404 MODEL_UNAVAILABLE`**: Verify `GROQ_MODEL` matches an active model enabled on your Groq account (e.g. `openai/gpt-oss-20b`, `openai/gpt-oss-120b`, or `qwen/qwen3.8-27b`).
   - **`HTTP 429 RATE_LIMITED`**: Check token/minute usage; keep `GROQ_MODEL=openai/gpt-oss-20b` for lower TPM pressure and verify `/api/chat/status?probe=true`.
   - **Keys not picked up locally**: Confirm root `.env` (not `.env.example`) exists with `GROQ_API_KEY` and `TAVILY_API_KEY`.
