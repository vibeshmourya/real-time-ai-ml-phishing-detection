# PRAHAR 2.0 — PRODUCTION DEPLOYMENT & OPERATIONS GUIDE

## 1. Deployment Architecture

Prahar 2.0 uses a 4-tier architecture:
- **Frontend (React 18 / Vite / Tailwind):** Served either by the production Nginx container (`docker-compose.prod.yml`) or hosted on **Vercel** (`vercel.json`) pointing to the public HTTPS backend URL (`VITE_API_URL=https://api.your-domain.com/api`).
- **Backend (Spring Boot 3.3.4 / Java 17):** Deployed on **Railway** or via Docker (`backend/Dockerfile`) with `SPRING_PROFILES_ACTIVE=prod`.
- **ML Microservice (FastAPI / Python 3.11):** Private Docker service (`ml-service/Dockerfile`) on an internal network (`app-internal-network`), protected by `X-ML-API-Key` service-to-service authentication.
- **Database (MySQL 8.0):** Managed MySQL (RDS / Cloud SQL / Railway MySQL) or isolated Docker MySQL (`db-isolated-network`), managed via **Flyway** (`classpath:db/migration`) with `ddl-auto: validate`.
- **Browser Extension (Chromium MV3):** Distributed separately (Chrome Web Store / enterprise policy / unpacked) and configured via popup Settings to target the public HTTPS backend URL.

---

## 2. Mandatory Production Secrets & Environment Variables

Generate cryptographically random secrets before deployment (never reuse development placeholders):

```bash
# 256-bit JWT signing secret (64 hex chars)
openssl rand -hex 32

# Service-to-service ML API key
openssl rand -hex 32

# Strong DB password
openssl rand -base64 32
```

Required production variables (see `.env.example` for full list):
- `SPRING_PROFILES_ACTIVE=prod`
- `DB_HOST`, `DB_PORT=3306`, `DB_NAME=phishshield_db`, `DB_USER`, `DB_PASSWORD`, `DB_SSL_MODE=REQUIRED`, `DB_VERIFY_SERVER_CERT=true` (set `false` only if using self-signed internal Docker MySQL without custom CA)
- `JWT_SECRET` (minimum 32 chars; startup fails fast if missing, short, or equal to dev placeholder)
- `ML_SERVICE_URL=http://ml-service:8000` (or private internal URL)
- `ML_SERVICE_API_KEY` (must match between `backend` and `ml-service`)
- `CORS_ALLOWED_ORIGINS` (exact production origins, e.g. `https://prahar.your-domain.com,chrome-extension://<EXTENSION_ID>`)
- `GROQ_API_KEY`, `GROQ_MODEL=openai/gpt-oss-120b` (or `openai/gpt-oss-20b`), `TAVILY_API_KEY`

> **Security Advisory:** Rotate any `GROQ_API_KEY` or `TAVILY_API_KEY` previously used in local development before production go-live. Never place backend secrets in `VITE_*` variables or `.env.example`.

---

## 3. Database Setup, Flyway Migrations & Backup/Restore

### Initial Setup & Migrations
- Schema is managed automatically by **Flyway** (`backend/src/main/resources/db/migration/V1__initial_schema.sql`) when `mysql` or `prod` profile is active.
- Hibernate runs with `ddl-auto: validate` in `mysql` and `prod` profiles — it never alters tables automatically.
- For least-privilege production DB users, adapt `database/production_hardening.sql` with real generated passwords before executing as DBA (never mount raw `${VAR}` `.sql` files into `/docker-entrypoint-initdb.d/`).

### Backup Procedure
```bash
# Logical consistent backup with GTID/transaction snapshot
mysqldump --single-transaction --routines --triggers --set-gtid-purged=OFF \
  -h <DB_HOST> -u <DB_USER> -p <DB_NAME> | gzip > prahar_backup_$(date +%Y%m%d_%H%M%S).sql.gz
```

### Restore Procedure
```bash
gunzip -c prahar_backup_YYYYMMDD_HHMMSS.sql.gz | mysql -h <DB_HOST> -u <DB_USER> -p <DB_NAME>
```

---

## 4. Docker Compose Production Deployment (Self-Hosted / VM)

1. Copy `.env.example` to `.env` and populate all production secrets.
2. Obtain real TLS certificates (e.g., via Let's Encrypt / Certbot) and place `fullchain.pem` and `privkey.pem` in `./certs/` (or set `TLS_CERTS_DIR`).
3. Validate Compose configuration:
   ```bash
   docker compose -f docker-compose.prod.yml config
   ```
4. Build and start all services:
   ```bash
   docker compose -f docker-compose.prod.yml up -d --build
   ```
5. Verify health & readiness:
   - `curl -f https://your-domain.com/api/health`
   - `curl -f https://your-domain.com/api/health/readiness`

---

## 5. Split Cloud Deployment (Vercel + Railway)

1. **MySQL 8.0:** Provision Managed MySQL with TLS enabled (`require_secure_transport=ON`).
2. **ML Service (Railway Private Service):** Deploy `./ml-service` using `ml-service/Dockerfile`. Set `APP_ENV=production`, `APP_PORT=8000`, `ML_SERVICE_API_KEY=<secret>`, `ALLOWED_ORIGINS=` (empty). Do not assign a public domain.
3. **Backend (Railway Public HTTPS Service):** Deploy `./backend` using `backend/Dockerfile`. Set `SPRING_PROFILES_ACTIVE=prod`, `ML_SERVICE_URL=http://<ml-private-host>:8000`, `ML_SERVICE_API_KEY=<same-secret>`, `CORS_ALLOWED_ORIGINS=https://your-app.vercel.app,chrome-extension://<EXTENSION_ID>`, and DB/JWT/AI secrets.
4. **Frontend (Vercel):** Set Root Directory to `frontend` (or use root `vercel.json`), Build Command `npm run build`, Output Directory `dist`, and environment variable `VITE_API_URL=https://<backend-railway-domain>/api`.

---

## 6. Browser Extension Production Setup

1. Open Prahar Extension Popup -> **Settings**.
2. Set **Prahar Backend URL** to `https://api.your-domain.com` (no trailing slash).
3. Add `chrome-extension://<YOUR_PUBLISHED_EXTENSION_ID>` to backend `CORS_ALLOWED_ORIGINS`.
4. Never embed API keys or secrets inside extension source files.

---

## 7. Health Checks, Monitoring & Graceful Shutdown

- **Backend Liveness:** `GET /api/health`
- **Backend Readiness:** `GET /api/health/readiness` (checks DB, ML service, and AI provider config)
- **ML Liveness:** `GET /health`
- **ML Readiness:** `GET /ready` (returns `503` if model is not loaded)
- **Graceful Shutdown:** Spring Boot (`server.shutdown: graceful`, 20s phase timeout) and Uvicorn (`--timeout-graceful-shutdown 15`).

---

## 8. Pre-Go-Live Deployment Checklist

- [ ] `JWT_SECRET` generated (`>= 32` chars, not dev placeholder)
- [ ] `ML_SERVICE_API_KEY` generated and shared between `backend` and `ml-service`
- [ ] `DB_PASSWORD` & `DB_ROOT_PASSWORD` strong and stored in secret manager / `.env` (never committed)
- [ ] `GROQ_API_KEY` and `TAVILY_API_KEY` rotated for production
- [ ] Real TLS certificates mounted at `/etc/nginx/certs/{fullchain.pem,privkey.pem}` (or platform-managed TLS)
- [ ] `CORS_ALLOWED_ORIGINS` locked to exact production frontend & extension origins
- [ ] Automated backups scheduled and restore tested on staging
- [ ] Independent ML phishing corpus evaluation completed if relying on standalone ML probabilities (current `model_metadata.json` is marked `UNVERIFIED_ON_INDEPENDENT_CORPUS`)

