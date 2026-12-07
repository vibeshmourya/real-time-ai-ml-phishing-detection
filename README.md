# Prahar 2.0 - Enterprise Cyber Safety, Phishing Detection & Fraud Response Platform

[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.3.4-brightgreen.svg)](https://spring.io/projects/spring-boot)
[![Java](https://img.shields.io/badge/Java-17%20%2F%2021%20%2F%2025-orange.svg)](https://www.oracle.com/java/)
[![FastAPI](https://img.shields.io/badge/FastAPI-0.111.0-teal.svg)](https://fastapi.tiangolo.com/)
[![React](https://img.shields.io/badge/React-18.x-blue.svg)](https://reactjs.org/)
[![Vite](https://img.shields.io/badge/Vite-5.x-purple.svg)](https://vitejs.dev/)
[![Docker](https://img.shields.io/badge/Docker-Compose-2496ED.svg)](https://www.docker.com/)
[![License](https://img.shields.io/badge/License-MIT-green.svg)](LICENSE)

> **Tagline:** *Detect. Understand. Stay Safe.*  
> **Mission:** Empower citizens, employees, and families to detect phishing and cyber fraud, understand deceptive tactics, organize personal financial activity securely, and execute immediate containment actions during critical emergencies.

---

## 🛡️ Prahar 2.0 Core Capabilities

### 1. Multi-Channel Phishing & Threat Scanner
Inspect URLs, SMS/messaging texts, email bodies, screenshot OCR images, and decoded QR codes. Combines 30+ structural/lexical indicators, SSRF security guards, and machine learning inference (FastAPI + XGBoost/RandomForest).

### 2. Advanced NLP Conversational Assistant ("Ask Prahar")
A context-aware, multi-turn AI safety assistant powered strictly by **Groq API** (`openai/gpt-oss-20b` default; manually configurable to `openai/gpt-oss-120b` or `qwen/qwen3.8-27b`), **Tavily Web Search API** (live cyber advisories and verified source citations), and Prahar's local NLP pipeline (Normalizer, Entity Extractor, Intent Classifier, Dialogue Context, and Allowlisted Tool Invocations). **Google Gemini has been completely removed**; if Groq is unavailable or rate-limited, Ask Prahar preserves any retrieved Tavily citations and falls back deterministically to Prahar's local cyber-safety rules. See the [Ask Prahar AI Deep Dive](#-ask-prahar-ai--in-depth-architecture-groq--tavily-integration) below and [docs/PRAHAR_GROQ_INTEGRATION.md](docs/PRAHAR_GROQ_INTEGRATION.md).

### 3. Personal Finance & Transaction Monitor ("My Money & Transactions")
Helps users record and monitor financial records without claiming unauthorized live bank access:
* **Ingestion Channels:** Manual entry, bank statement CSV upload, and pasted SMS alert parsing.
* **SHA-256 Fingerprint Deduplication:** Automatically skips re-uploaded CSV records.
* **Explainable Anomaly Alerts:** Transparent statistical rules flagging outlier debits (>3x average), duplicate transactions within 24 hours, and uncategorized large charges.
* **Cash Flow Ledger:** Inflows, outflows, net cash flow, and category spending summaries with CSV export.

### 4. Fraud Incident Response Centre ("Fraud & Safety Centre")
Step-by-step incident containment and reporting workflows:
* **Indian Cybercrime Protocol:** Integrated access to the **1930 Helpline** and National Cyber Crime Reporting Portal ([cybercrime.gov.in](https://cybercrime.gov.in/)) prioritizing the **Golden Hour (2-3 hours)** window for freezing transit funds.
* **Dispute Letter Generator:** Automatically compiles formal complaint drafts addressed to Bank Branch Managers and Cyber Crime Police quoting the **RBI Zero-Liability Circular** (`RBI/2017-18/15`) and **IT Act 2000** (`Sections 43A, 66C, 66D`).
* **Incident Lifecycle Tracker:** Interactive checklists with real-time status progression (`Action Required`, `Report Prepared`, `Submitted Externally`, `Resolved`).

### 5. Real-Time Alerts & Persistent Notification Centre
* **Real Application Events Only:** Alerts generated strictly from verified scans (risk $\ge 35$), suspicious QR/screenshots, and fraud incidents. Zero synthetic fabrication.
* **Server-Sent Events (SSE):** One-way real-time alert pushes with bounded user connection limits, 25s heartbeat keep-alives, and automatic reconnection.
* **Strict Ownership & Idempotency:** DB-level authorization checks preventing cross-user alert leakage; SHA-256 idempotency keys preventing alert duplicates.

### 6. Personal Mobile Safety ("My Device Safety")
User-guided workflows for mobile emergency scenarios:
* **Stolen / Lost Phone:** Indian carrier SIM suspension hotlines (Jio, Airtel, Vi, BSNL), official IMEI blacklisting via India's Central Equipment Identity Register ([ceir.gov.in](https://www.ceir.gov.in/)), and remote device wipe.
* **SIM Swap Containment:** Immediate telecom carrier verification and NetBanking locks.
* **Malicious APK Containment:** Airplane mode isolation, Android Safe Mode boot procedures, and Device Administrator revocation.

### 7. Cyber Awareness Hub ("Learn")
Interactive simulation quizzes, scam encyclopedia, real-world fraud case studies, and multilingual support (English, Hindi, Kannada).

---

## 📐 Architecture & Service Dependencies

```text
                                          PRAHAR 2.0
                                 Detect. Understand. Stay Safe.
                                               │
          ┌──────────────────┬─────────────────┼──────────────────┬──────────────────┐
          ↓                  ↓                 ↓                  ↓                  ↓
        SCAN             MY MONEY        SAFETY CENTRE       ASK PRAHAR        DEVICE SAFETY
    (Multi-Channel)   (Ledger & Rules)  (1930 & Disputes)   (NLP Assistant)   (CEIR & Malware)
          │                  │                 │                  │                  │
          └──────────────────┴─────────────────┼──────────────────┴──────────────────┘
                                               ▼
                         React 18 + Vite + Tailwind CSS Frontend
                                (Reverse Proxy Nginx / Port 3000)
                                               │
                                 (JWT Bearer / X-Request-ID)
                                               ▼
                          Spring Boot 3.3.4 API (Port 8080)
          ┌────────────────────────────────────┼────────────────────────────────────┐
          ↓                                    ↓                                    ↓
MySQL 8.0 Database (Port 3306)     FastAPI ML Service (Port 8000)       Groq LLM + Tavily Web Search
(Users, Scans, Incidents,          (Feature Extractor, Model Loader,    (Server-Side Proxied Reasoning
 Notifications, Chat History)      XGBoost / Heuristics Engine)         & Grounded Source Citations)
```

---

## 🤖 Ask Prahar AI — In-Depth Architecture, Groq & Tavily Integration

Ask Prahar enforces a **strict three-layer AI & retrieval architecture** with **zero Google Gemini dependencies or fallback paths**:

1. **Groq API (Sole External LLM)**: Executes conversational reasoning, follow-up dialogue synthesis, multilingual responses (English, Hindi/Hinglish, Kannada/Kanglish), and allowlisted internal tool calling via Groq's OpenAI-compatible Chat Completions endpoint (`https://api.groq.com/openai/v1/chat/completions`).
2. **Tavily Search API (Dedicated Web Grounding)**: Retrieves live cybersecurity advisories (RBI, NPCI, CERT-In, I4C), scam reports, and official procedure pages (`https://api.tavily.com/search`) only when external verification adds value.
3. **Prahar Deterministic NLP Pipeline (Pre-Processor & Automatic Fallback)**: Performs input sanitization, entity extraction, dialogue-context reconstruction, intent classification, and deterministic local safety guidance whenever Groq is unconfigured, timed out, or rate-limited (`HTTP 429`).

> **Strict Provider Policy:** Legacy `AI_PROVIDER=gemini` values are intercepted by `ChatService.resolveActiveProvider()`, logged as deprecated, and routed through Groq configuration. Ask Prahar never silently switches external LLM providers or models on failure.

---

### How Ask Prahar Works (End-to-End Pipeline)

```text
React Chat UI (PraharChatbot.jsx / ChatAssistantPage.jsx + ChatMessageWidgets.jsx)
   │  POST /api/chat (message, up to 6 recent client turns, optional scan context)
   ▼
Spring Boot Security & Rate Limiting (JwtAuthenticationFilter + RateLimitingFilter)
   ▼
ChatController
   ├─ Authenticated user? Auto-create thread (if needed), load up to 10 DB turns,
   │  and persist both user turn and assistant reply via ChatHistoryService
   ▼
ChatService.processChat(...)
   ├─ SensitiveDataScrubber + NlpNormalizer + EntityExtractor + DialogueContext + IntentClassifier
   ├─ Determine detail level (SHORT -> maxTokensOverride 200; default -> 1024)
   ├─ Build safety/persona system prompt via PraharSystemPromptBuilder
   ▼
AskPraharOrchestrator.orchestrateLiveResponse(...)
   ├─ Step 1: TavilySearchPlanner decides if external web grounding is needed
   │          └─ If yes: TavilySearchService -> TavilyResultNormalizer (cache/SSRF/injection check)
   │             and injects [Web Search Evidence] into the system prompt
   ├─ Step 2: GroqChatService sends system prompt + scrubbed history (<=8 turns / <=6000 chars)
   │          + user message + 6 allowlisted tool schemas to GroqClientService
   ├─ Step 3: If Groq invokes tools, PraharToolExecutor validates allowlist, auth/ownership,
   │          and SSRF rules, runs tools, and Groq synthesizes the final reply
   ├─ Step 4: GroqChatService strips unsupported model citation artifacts (e.g. 【...†source】)
   ▼
ChatResponse (+ citations, sourcesCount, webSearchUsed, liveAi, provider, fallbackUsed, searchNotice)
   └─ On Groq failure: ProviderFallbackManager recovers retrieved Tavily citations (<=5),
      attaches sanitized fallbackReason, and merges deterministic Prahar NLP guidance
```

#### Step-by-Step Execution Lifecycle
1. **Frontend Dispatch & UI Rendering ([`PraharChatbot.jsx`](frontend/src/components/PraharChatbot.jsx), [`ChatAssistantPage.jsx`](frontend/src/pages/ChatAssistantPage.jsx), [`ChatMessageWidgets.jsx`](frontend/src/components/ChatMessageWidgets.jsx))**:
   * Calls `GET /api/chat/status` on open to display `ProviderStatusBadge` (`live`, `degraded`, `rules`, or `offline`) and Tavily `Web Search` readiness.
   * Sends `POST /api/chat` with the message, up to `6` recent turns from `sessionStorage`, `conversationId`, and any active scan context (`scanId`, `scanUrl`, `scanRiskScore`, `scanRiskLevel`, `scanThreatCategory`, `scanExplanation`).
   * Safely parses and renders Markdown headings, bold/italic text, ordered/unordered lists, fenced/inline code blocks, HTML tables, `MessageStatusBadges` (web search / fallback notice), and clickable `http(s)` links inside `CitationSourcesPanel`. If the backend is unreachable, provides local offline emergency guidance.
2. **Controller & DB Conversation Persistence ([`ChatController.java`](backend/src/main/java/com/phishshield/controller/ChatController.java))**:
   * Exposes public/authenticated `POST /api/chat` and `POST /api/chat/message`, plus public `GET /api/chat/status`.
   * For authenticated sessions, automatically creates a conversation when `conversationId` is omitted, loads up to `10` recent DB turns if client history was omitted, and persists user and assistant turns via `ChatHistoryService`.
3. **NLP Pre-Processing & Entity Tracking ([`ChatService.java`](backend/src/main/java/com/phishshield/service/ChatService.java))**:
   * Runs `sanitizeInput`, `NlpNormalizer.normalize`, `EntityExtractor.extract` (extracting amounts, currency, payment channel, bank/institution, OTP/link/app-download flags, and transaction references), and `DialogueContext` over the last `10` turns.
   * Runs `IntentClassifier.classify` to classify intent and follow-up context for system prompt enrichment, search planning, follow-up chip generation, and fallback routing—without restricting normal queries from reaching Groq.
4. **Persona, Multilingual & Security Prompting ([`PraharSystemPromptBuilder.java`](backend/src/main/java/com/phishshield/service/ai/PraharSystemPromptBuilder.java))**:
   * Embeds **Ask Prahar's** identity and official cyber emergency workflows: calling **1930** during the Golden Hour, reporting at `https://cybercrime.gov.in/`, blocking lost device IMEIs at `https://www.ceir.gov.in/`, and freezing bank/UPI/SIM channels—while never guaranteeing fund recovery or claiming HTTPS equals safety.
   * Detects active language signals (`en`, `hi`/`hi-en`, `kn`/`kn-en`) across current and previous turns to maintain English, Hindi, or Kannada continuity across follow-ups.
   * Marks all pasted SMS/emails, URLs, and retrieved web snippets strictly as **UNTRUSTED DATA** to defend against prompt injection, and injects ownership-verified `URLScan` details (`Risk Score`, `Verified Verdict`) with strict non-contradiction rules.
5. **Selective Tavily Search & Normalization ([`TavilySearchPlanner.java`](backend/src/main/java/com/phishshield/service/ai/TavilySearchPlanner.java), [`TavilyResultNormalizer.java`](backend/src/main/java/com/phishshield/service/ai/TavilyResultNormalizer.java))**:
   * **Skips Tavily** for greetings (`hi`, `hello`, `namaste`, `thanks`), static conceptual questions (`what is`, `define`, `explain`, `difference between` without current-event keywords), and internal scan/account queries (`EXPLAIN_SCAN`, `USER_SCAN_HISTORY`, `TRANSACTION_*`, `ASSISTANT_IDENTITY`) unless web lookup is explicitly requested.
   * **Triggers Tavily** (`topic="news"` or `"general"`) for explicit web-search requests, temporal/current cyber threat terms (`latest`, `today`, `advisory`, `RBI`, `NPCI`, `CERT-In`, `SEBI`, `TRAI`, `CVE-`, `zero-day`, `data breach`, `2025/2026/2027`), official UPI fraud procedures, and website genuineness checks. Automatically appends `"India official"` to UPI/RBI/NPCI/1930 queries when needed and caps queries at `300` characters.
   * **Sanitization**: Rejects items with relevance score `< 0.15`, non-HTTP(S) schemes, URLs with embedded user credentials (`user:pass@`), `localhost`/`.local`/`.internal`/loopback/private RFC-1918/link-local hosts, HTML tags, zero-width control chars, and prompt-injection delimiters (`[SYSTEM]`, `[WEB SEARCH EVIDENCE]`, `<|im_start|>`, etc.), while deduplicating URLs and capping summaries at `400` characters.
6. **Allowlisted Tool Calling & Artifact Cleanup ([`PraharToolExecutor.java`](backend/src/main/java/com/phishshield/service/ai/PraharToolExecutor.java), [`GroqChatService.java`](backend/src/main/java/com/phishshield/service/ai/GroqChatService.java))**:
   * Groq receives `tool_choice="auto"` with **6 strictly allowlisted tools** (unauthorized tool calls are blocked and logged):
     * `analyze_url`: Validates target URL through `SSRFProtectionService` and evaluates heuristic phishing rules (`RuleEngineService`).
     * `explain_scan_result`: Fetches a scan record after verifying authentication/resource ownership.
     * `search_threat_intelligence`: Executes Tavily lookup (deduplicates normalized queries within the same turn and enforces a max budget of `2` tool web searches per turn).
     * `get_user_scan_history`: Returns recent URL scans for the authenticated user.
     * `get_transaction_summary`: Returns personal inflow/outflow/flagged transaction summary for the authenticated user.
     * `get_user_incidents`: Returns reported fraud incidents for the authenticated user.
   * When Groq returns tool calls, `PraharToolExecutor` executes them locally and sends the tool results back to Groq for final answer synthesis.
   * `GroqChatService.cleanModelArtifacts()` strips unsupported model-generated citation markers (`【...†...】`, `[N†source]`) before returning the final response while preserving Markdown formatting and real Tavily URLs.

---

### How `GROQ_API_KEY` and `TAVILY_API_KEY` Are Loaded, Protected & Used

1. **Local Environment Loading (Never Committed to Git)**:
   * Store credentials locally in the root `.env` file (created from `.env.example`, which contains blank placeholders only). `.gitignore` ignores `.env`, `.env.*` (`!.env.example`), `.env.local`, `backend/.env`, `frontend/.env`, and `frontend/dist/`.
   * **`DotEnvEnvironmentPostProcessor`** (registered in `backend/src/main/resources/META-INF/spring.factories`) automatically loads `backend/.env`, `./.env`, or `../.env` on Spring Boot startup (skipped during `test` profile so tests remain hermetic). This makes running `mvn spring-boot:run` work identically from either the repo root or `backend/`, as well as via `start_services.ps1` or Docker Compose.
   * **`start_services.ps1`** loads root `.env` into process variables for the child processes and prints only safe boolean status lines (`Groq configuration: Loaded`, `Tavily configuration: Loaded`, `Groq model: openai/gpt-oss-20b`) without ever echoing secret values.
2. **Server-Side Usage of `GROQ_API_KEY` (`GroqConfig` + `GroqClientService`)**:
   * Bound from `GROQ_API_KEY` (`app.groq.api-key`) and sent **strictly from the Spring Boot backend** in the HTTP `Authorization: Bearer <GROQ_API_KEY>` header to `POST https://api.groq.com/openai/v1/chat/completions`.
   * Managed with pooled `RestClient` instances (`max pool size = 8`, default `30s` connect/read timeout), `temperature=0.3`, `maxTokens=1024`, a `1 MB` (`1,048,576` chars) max response guard, and bounded transient retries (`GROQ_MAX_RETRIES`, default `0`, clamped `0..2`, retrying only `NETWORK_ERROR` or `HTTP 502/503/504`).
   * Bounds multi-turn history to the most recent `8` turns (`2,000` chars per turn, `6,000` chars total), running `SensitiveDataScrubber` over every history turn and the current user message before leaving the backend.
3. **Server-Side Usage of `TAVILY_API_KEY` (`TavilyConfig` + `TavilySearchService`)**:
   * Bound from `TAVILY_API_KEY` (`app.tavily.api-key`) and sent **strictly server-side** in the HTTP `Authorization: Bearer <TAVILY_API_KEY>` header to `POST https://api.tavily.com/search` (`max_results=5`, `search_depth=basic`, `include_answer=true`, `15s` timeout).
   * Scrubs search queries via `SensitiveDataScrubber` before dispatch, enforces a `512 KB` (`524,288` chars) response limit, and caches normalized results in an in-memory bounded cache (`200` max entries, `30`-minute TTL) to reduce external API calls and latency.
4. **Zero Credential Exposure Guarantees**:
   * The React frontend bundle (`frontend/dist/`) contains **no** `GROQ_API_KEY`, `TAVILY_API_KEY`, or provider prefixes—verified via pre-release bundle scans.
   * Status diagnostics (`GET /api/chat/status`) expose only safe boolean flags (`configured`, `hasApiKey`) and never return raw API keys (`TavilyConfig.getMaskedApiKey()` masks keys when referenced internally), while `LLMProviderException.sanitizeMessage(...)` strips `key`/`token`/`bearer`/`secret`/`authorization` patterns as well as `gsk_`, `tvly-`, `AIza`, and `sk-` tokens before logging or returning fallback reasons.

---

### Fallback & Failure Handling (`ProviderFallbackManager`)

| Condition | Runtime Behavior | Metadata Returned |
| :--- | :--- | :--- |
| **Groq Healthy + Tavily Not Needed** | Groq answers directly using system prompt, NLP context, and optional internal tools | `liveAi: true`, `provider: "groq"`, `webSearchUsed: false`, `fallbackUsed: false` |
| **Groq Healthy + Tavily Grounded** | Tavily retrieves & sanitizes sources; Groq synthesizes grounded answer with citations | `liveAi: true`, `provider: "groq"`, `webSearchUsed: true`, `citations: [...]`, `sourcesCount: N` |
| **Groq Healthy + Tavily Unavailable** | Groq still answers from cyber-safety knowledge; UI shows transparent search notice | `liveAi: true`, `webSearchUsed: false`, `searchNotice: "..."` |
| **Groq Key Missing / Disabled** | Optional Tavily search runs via `runWebSearchFallback`; deterministic Prahar NLP guidance returned with any verified citations (`<=5`) | `liveAi: false`, `provider: "groq_unconfigured"`, `fallbackUsed: true`, `fallbackReason: "..."` |
| **Groq Timeout / `429` / `401` / Error** | Catches `OrchestratedProviderException`, preserves any pre-fetched Tavily findings under `### Verified Web Sources (Tavily Live Search)`, and serves verified Prahar NLP safety steps | `liveAi: false`, `provider: "groq_fallback"`, `fallbackUsed: true`, `fallbackReason: "..."` |

---

### Ask Prahar Environment Variables & Endpoints

| Variable | Default | Purpose |
| :--- | :--- | :--- |
| `AI_PROVIDER` | `groq` | Active LLM mode (`groq` or `none`; legacy `gemini` automatically routes to `groq`) |
| `GROQ_API_KEY` | *(blank in `.env.example`)* | Groq API Bearer key (must be set locally in `.env`) |
| `GROQ_MODEL` | `openai/gpt-oss-20b` | Default Groq model (manual alternatives: `openai/gpt-oss-120b`, `qwen/qwen3.8-27b`) |
| `GROQ_BASE_URL` | `https://api.groq.com/openai/v1` | OpenAI-compatible Groq base URL |
| `GROQ_TIMEOUT_SECONDS` | `30` | HTTP connect & read timeout for Groq requests |
| `GROQ_MAX_TOKENS` | `1024` | Max output tokens per Groq completion (`200` when `SHORT` reply detected) |
| `GROQ_TEMPERATURE` | `0.3` | Sampling temperature for focused security guidance |
| `GROQ_MAX_RETRIES` | `0` | Bounded transient retries (`0..2`) on network errors or `502/503/504` |
| `GROQ_ENABLED` | `true` | Enables or disables external Groq inference |
| `AI_FALLBACK_ENABLED` | `true` | Enables deterministic Prahar NLP fallback on Groq failure |
| `TAVILY_API_KEY` | *(blank in `.env.example`)* | Tavily Search API Bearer key (must be set locally in `.env`) |
| `TAVILY_ENABLED` | `true` | Enables or disables live Tavily web grounding |
| `TAVILY_MAX_RESULTS` | `5` | Maximum normalized citations returned per search (`1..10`) |
| `TAVILY_SEARCH_DEPTH` | `basic` | Tavily search depth (`basic` or `advanced`) |
| `TAVILY_TIMEOUT_SECONDS` | `15` | HTTP connect & read timeout for Tavily search calls |
| `RATE_LIMIT_CHAT_PER_MIN` | `30` | Per-minute rate limit applied to `/api/chat` requests |

* **Endpoints:** `POST /api/chat` (or `/api/chat/message`), `GET /api/chat/status` (add `?probe=true` to test live Groq & Tavily connectivity safely), and authenticated conversation management at `/api/chat/conversations`.

---

## 🚀 Deployment & Startup Instructions

### Option A: Docker Compose Deployment

#### Prerequisites
- Docker Engine 24+ and Docker Compose v2.20+
- At least 4GB of free RAM and 10GB disk space

#### 1. Setup Environment Secrets
Copy the environment template and configure strong secrets:
```bash
cp .env.example .env
```
Ensure you change `DB_PASSWORD`, `DB_ROOT_PASSWORD`, and `JWT_SECRET` in `.env`.

#### 2. Launch All Services
```bash
docker compose up -d --build
```

#### 3. Verify Health & Logs
```bash
docker compose ps
docker compose logs -f backend
```

| Service | Container Name | Internal URL | Host URL | Health Endpoint |
| :--- | :--- | :--- | :--- | :--- |
| **Frontend** | `phishshield-frontend` | `http://frontend:80` | `http://localhost:3000` | `http://localhost:3000/` |
| **Backend** | `phishshield-backend` | `http://backend:8080` | `http://localhost:8080` | `http://localhost:8080/api/health` |
| **ML Microservice**| `phishshield-ml` | `http://ml-service:8000`| `http://localhost:8000` | `http://localhost:8000/health` |
| **MySQL Database** | `phishshield-mysql` | `mysql-db:3306` | `localhost:3306` | `mysqladmin ping` |

---

### Option B: Native Development Setup

#### Prerequisites
- Java JDK 17, 21, or 25
- Apache Maven 3.9+
- Python 3.11+
- Node.js 18+ & npm 9+
- MySQL Server 8.0+ (or use default development H2 in-memory profile)

#### 1. Python ML Microservice
```powershell
cd ml-service
python -m pip install -r requirements.txt
python -m uvicorn app.main:app --host 127.0.0.1 --port 8000 --reload
```
* Interactive API Documentation: `http://localhost:8000/docs`
* Run ML tests: `python -m pytest`

#### 2. Spring Boot Backend API
```powershell
cd backend
# Run with in-memory H2 database (Development Mode):
mvn spring-boot:run "-Dspring-boot.run.profiles=dev"

# Or run with MySQL (Production Mode):
mvn spring-boot:run "-Dspring-boot.run.profiles=mysql"
```
* API Server: `http://localhost:8080`
* Swagger UI: `http://localhost:8080/swagger-ui/index.html`
* Run Test Suite: `mvn test`

#### 3. React Frontend Web App
```powershell
cd frontend
npm install
npm run dev
```
* Development Web App: `http://localhost:3000` (configured in `frontend/vite.config.js`, proxying `/api` to `http://localhost:8080`)
* Build Production Bundle: `npm run build`

#### 4. Automated Multi-Service Script (Windows PowerShell)
```powershell
.\start_services.ps1
```

---

## 🩺 Health & Readiness Monitoring

Prahar distinguishes lightweight **liveness** from dependency-aware **readiness**:

### 1. Spring Boot Liveness Check
```http
GET /api/health
```
Response (`200 OK`):
```json
{
  "success": true,
  "message": "System is alive and operational",
  "data": {
    "status": "UP",
    "service": "prahar-backend",
    "version": "2.0.0",
    "timestamp": 1730000000000
  }
}
```

### 2. Comprehensive System Readiness Check
```http
GET /api/health/readiness
```
Probes real MySQL database connectivity and the FastAPI ML microservice status without exposing internal passwords or stack traces. To probe Ask Prahar Groq + Tavily readiness cleanly:
```http
GET /api/chat/status?probe=true
GET /api/health/readiness?probeAi=true
```

### 3. Request Correlation & Observability
All HTTP requests generate or propagate an `X-Request-ID` header. This UUID is attached to SLF4J MDC, outputting structured logs:
```text
2026-10-24 14:10:00.123 [http-nio-8080-exec-1] [a1b2c3d4-e5f6-7890-abcd-ef1234567890] INFO  c.p.controller.URLScanController - Initiated URL scan request
```

---

## 🗄️ Database Management & Backup Procedures

### Initial Schema & Seed
When starting MySQL, schemas are loaded in order:
1. `database/schema.sql`: Complete canonical table definitions, foreign keys, and indexes (Tables: `roles`, `users`, `url_scans`, `financial_transactions`, `fraud_incidents`, `chat_conversations`, `chat_messages`, `user_notifications`, `notification_preferences`).
2. `database/seed.sql`: Default administrative roles, threat categories, and cyber advisories.

### Incremental Migrations
- `database/migration_v2.sql`: Adds financial transactions and fraud incidents.
- `database/migration_v3.sql`: Adds user notifications and alert preferences.

### Backup & Restore Procedure
#### Backup (Database Dump):
```bash
docker exec phishshield-mysql mysqldump -u phishshield_user -p phishshield_db > backup_prahar_$(date +%Y%m%d_%H%M%S).sql
```
#### Restore:
```bash
docker exec -i phishshield-mysql mysql -u phishshield_user -p phishshield_db < backup_file.sql
```

---

## 🔒 Security & Best Practices

1. **Zero Secret Leakage:** `.gitignore` actively excludes `.env`, `*.pem`, `*.key`, and generated credentials. Groq, Tavily, JWT, and database secrets are never exposed to the client or browser bundle.
2. **SSRF Guard Active:** All URL scans and threat lookups are routed through `SsrfProtectionService`, resolving DNS records and blocking loopback (`127.0.0.1`), link-local (`169.254.169.254`), and private RFC-1918 subnets (`10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`).
3. **Sensitive Data Scrubbing:** `SensitiveDataScrubber` automatically redacts credit card numbers (Luhn-compliant), OTPs, CVVs, and banking PINs before persisting incident notes or chat messages.
4. **Least Privilege & Ownership:** All notification, incident, and transaction endpoints verify `userId == authenticatedUser.getId()`, returning HTTP 403 Forbidden on tamper attempts.

---

## 🧪 Automated Verification Summary (Ask Prahar Groq + Tavily Upgrade Verified)

Backend and frontend Node unit suites have been independently executed and verified on the current source revision:

| Component | Test Runner | Scope | Total Tests | Outcome |
| :--- | :--- | :--- | :--- | :--- |
| **Spring Boot API** | Maven Surefire | Backend JUnit Suite (`backend/src/test/java`) | **329** | **329 Passed** (0 Failures, 0 Errors, 0 Skipped) |
| **React/Vite Helpers** | Node Test Runner | `frontend/src/tests/*.test.js` | **36** | **36 Passed** (0 Failures, 0 Skipped) |

> *Note: Live external Groq/Tavily API calls are mocked deterministically during automated CI runs; Docker image builds and Vite bundle compilation (`npm install && npm run build`) run on target hosts with Docker/Node dependencies installed.*

---

## ⚡ Performance, Scalability & Load Testing
* 📊 **[Phase 29 Performance Baseline](file:///d:/MCA%20notes/MINI%20PRO%20SIH/docs/PHASE_29_BASELINE.md)**: Architectural component audit and pre-optimization bottleneck analysis.
* 📈 **[Performance Results Report](file:///d:/MCA%20notes/MINI%20PRO%20SIH/docs/PERFORMANCE_RESULTS.md)**: Measured benchmarks (sub-10ms URL scanning, 12,500 rule checks/sec, 61.3% bundle reduction).
* 🛠️ **[Load Testing Guide](file:///d:/MCA%20notes/MINI%20PRO%20SIH/docs/LOAD_TESTING_GUIDE.md)**: Instructions for running in-process multi-threaded load tests.

---

## 🎓 Final Academic Submission & Viva Dossier

For academic evaluators, university project guides, and external viva examiners, complete consolidated documentation is provided in `docs/`:
* 📋 **[Final Packaging Report](file:///d:/MCA%20notes/MINI%20PRO%20SIH/docs/PHASE_36_PACKAGING_REPORT.md)**: Verification of included/excluded files, startup commands, and submission readiness.
* 📑 **[Release Signoff Matrix](file:///d:/MCA%20notes/MINI%20PRO%20SIH/docs/PHASE_35_RELEASE_SIGNOFF.md)**: Multi-category assessment for academic evaluation vs. production staging.
* 🚀 **[Final Demonstration Guide](file:///d:/MCA%20notes/MINI%20PRO%20SIH/docs/PHASE_35_FINAL_DEMO.md)**: Safe 5-step live demonstration runbook with expected empirical behaviors.
* 🧪 **[End-to-End Regression Report](file:///d:/MCA%20notes/MINI%20PRO%20SIH/docs/PHASE_34_REGRESSION_REPORT.md)**: Detailed test logs across all 186 automated test cases.
* 🔬 **[ML Baseline & Evaluation Results](file:///d:/MCA%20notes/MINI%20PRO%20SIH/docs/PHASE_33_EVALUATION_RESULTS.md)**: Empirical comparison against 4 baselines, Wilson 95% CIs, and error analysis.
* 🎯 **[Comprehensive Viva Voce Bank](file:///d:/MCA%20notes/MINI%20PRO%20SIH/docs/PHASE_32_VIVA_BANK.md)**: 62 in-depth technical defense questions and evidence-backed answers.
* 🖥️ **[Academic Presentation Deck](file:///d:/MCA%20notes/MINI%20PRO%20SIH/docs/PHASE_32_PRESENTATION_CONTENT.md)**: 14-slide presentation content with structured sections.
* 📖 **[Comprehensive Academic Project Report](file:///d:/MCA%20notes/MINI%20PRO%20SIH/docs/PROJECT_REPORT.md)**: Full 21-section MCA project report adhering to academic dissertation standards.
* 📐 **[Architecture & Data-Flow Diagrams](file:///d:/MCA%20notes/MINI%20PRO%20SIH/docs/ARCHITECTURE_DIAGRAMS.md)**: High-resolution Mermaid diagrams for architecture, scan flow, ML pipeline, and deployment.

---

## 📄 License
Licensed under the MIT License.

