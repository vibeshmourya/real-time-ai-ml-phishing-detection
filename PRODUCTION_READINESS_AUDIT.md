# PRAHAR 2.0 — PRODUCTION READINESS AUDIT

**Audit Date:** 2026-12-19  
**Scope:** Full-stack audit of Backend (Spring Boot 3.3.4 / Java 17), ML Service (FastAPI / Python 3.11), Frontend (React 18 / Vite / Tailwind), Database (MySQL 8.0), Browser Extension (MV3), Docker/Compose, Nginx, Secrets, and CI/Deployment configuration.

---

## Summary of Findings

| Severity | Count | Key Themes |
| :--- | :---: | :--- |
| **Critical** | 8 | Exec-form env var bug in `backend/Dockerfile`, missing frontend build in `docker-compose.prod.yml`, missing dummy SSL certs crashing `nginx.prod.conf`, hardcoded JWT/DB fallback secrets, unauthenticated ML service with wildcard CORS, unpinned/toy-dataset ML model claiming 100% accuracy, missing Flyway/Liquibase migrations, unexpanded `${APP_DB_PASSWORD}` in `production_hardening.sql`. |
| **High** | 7 | `server.error.include-message: always` & Swagger UI exposed in prod, unbounded file upload reads & raw exception strings in ML service, missing `/ready` endpoint in ML service, `graceful` shutdown not configured, backend-to-ML missing service auth token, `docker-compose.prod.yml` missing ML auth & frontend build, `ml-service/app/config.py` port mismatch (`8001` vs `8000`). |
| **Medium** | 5 | Missing `.env.development.example` & `.env.production.example`, browser extension hardcoded `localhost:8080` default & missing production setup docs, `backend` `application-prod.yml` SSL verification alignment with Docker MySQL vs Managed MySQL, `requirements.txt` unpinned ML dependencies, missing `DEPLOYMENT.md` unified runbook. |
| **Low** | 2 | `frontend/nginx.conf` missing `client_max_body_size` for 10MB image uploads, `docker-compose.yml` using deprecated `version: '3.8'` key. |

---

## Detailed Audit Log

### 1. Backend Dockerfile Exec-Form Variable Expansion Bug
- **Issue Description:** `backend/Dockerfile` uses exec-form `ENTRYPOINT ["java", ..., "-Dspring.profiles.active=${SPRING_PROFILES_ACTIVE:mysql}", "-jar", "app.jar"]`. Docker exec-form does not invoke a shell, so `${SPRING_PROFILES_ACTIVE:mysql}` is passed literally to the JVM, overriding the `SPRING_PROFILES_ACTIVE=prod` environment variable and failing to activate the production profile. It also lacks container memory tuning (`-XX:MaxRAMPercentage=75.0`).
- **Severity:** Critical
- **Affected File:** `backend/Dockerfile`
- **Required Correction:** Use `sh -c "exec java ..."` (without overriding `SPRING_PROFILES_ACTIVE` via malformed `-D` syntax, letting Spring Boot read `SPRING_PROFILES_ACTIVE` natively with a valid fallback), configure container-aware JVM flags, and preserve the non-root `appuser`.
- **Verification Method:** `docker build` and container startup inspection with `SPRING_PROFILES_ACTIVE=prod`.
- **Final Status:** FIXED

### 2. Production Docker Compose Missing Frontend Build & Broken Volume
- **Issue Description:** `docker-compose.prod.yml` mounts a named volume `frontend_dist:/usr/share/nginx/html:ro` into `proxy`, but no service builds or populates `frontend_dist`. Additionally, `proxy` relies on `./frontend/nginx.prod.conf` which references non-existent `/etc/nginx/ssl/dummy.crt` and `/etc/nginx/ssl/dummy.key` and hardcodes `prahar.security.example.com`.
- **Severity:** Critical
- **Affected File:** `docker-compose.prod.yml`, `frontend/nginx.prod.conf`, `frontend/Dockerfile`
- **Required Correction:** Build the React/Vite frontend via a multi-stage `frontend/Dockerfile` (or `proxy` build context) that compiles `/app/dist` directly into the Nginx image, remove the empty `frontend_dist` volume dependency, parameterize/clean Nginx TLS configuration (using `envsubst` or clear mounted cert paths without missing dummy cert crashes), and remove hardcoded domain assumptions.
- **Verification Method:** `docker compose -f docker-compose.prod.yml config` and `docker build` of frontend/proxy image.
- **Final Status:** FIXED

### 3. Hardcoded Fallback JWT Secret & Database Passwords
- **Issue Description:** `backend/src/main/resources/application.yml` and `JwtTokenProvider.java` contain a hardcoded fallback JWT secret (`404E635266556A586E3272357538782F413F4428472B4B6250645367566B5970`). `application-mysql.yml` contains a hardcoded fallback DB password (`phishshield_secure_password_2026`). While `application-prod.yml` uses `${JWT_SECRET}`, `JwtTokenProvider` should also fail fast in production if `JWT_SECRET` is missing, weak, or equal to the dev default.
- **Severity:** Critical
- **Affected File:** `backend/src/main/resources/application.yml`, `backend/src/main/java/com/phishshield/security/JwtTokenProvider.java`, `backend/src/main/resources/application-mysql.yml`, `docker-compose.yml`
- **Required Correction:** Remove insecure hardcoded secrets from `application.yml` (move dev-only defaults to `application-dev.yml` or require explicit env vars), add startup validation in `JwtTokenProvider` / a `@Component` validator so `prod` profile fails fast if `JWT_SECRET` is missing, shorter than 32 bytes, or matches known dev placeholders, and require `DB_PASSWORD` in `prod`.
- **Verification Method:** Automated unit/integration test asserting `prod` startup fails when `JWT_SECRET` is missing or weak; `grep` scan for leaked secrets.
- **Final Status:** FIXED

### 4. Unauthenticated ML Service & Wildcard CORS
- **Issue Description:** `ml-service/app/main.py` enables `CORSMiddleware` with `allow_origins=["*"]` and `allow_credentials=True`. `ml-service/app/api/routes.py` exposes `/predict`, `/ocr`, `/qr`, `/features`, `/model/info`, and `/model/evaluations` with zero authentication.
- **Severity:** Critical
- **Affected File:** `ml-service/app/main.py`, `ml-service/app/config.py`, `ml-service/app/api/routes.py`, `backend/src/main/java/com/phishshield/service/MLServiceClient.java`
- **Required Correction:** Remove wildcard CORS (`allow_origins` configured from `ALLOWED_ORIGINS` env var, empty by default for private service-to-service), enforce `X-ML-API-Key` shared-secret header verification on prediction/inspection endpoints (when `ML_SERVICE_API_KEY` is configured, and required in `APP_ENV=production`), and update `MLServiceClient.java` to send `X-ML-API-Key`.
- **Verification Method:** Pytest tests for 401/403 on unauthorized requests and 200 with valid key; Java integration test verifying header propagation.
- **Final Status:** FIXED

### 5. ML Model 100% Accuracy Claims & Dataset/Validation Gaps
- **Issue Description:** `ml-service/models/model_metadata.json` and `evaluation/*_eval.json` report `1.0` (100%) accuracy, precision, recall, F1, and ROC-AUC. Inspection shows `ml-service/data/raw/phishing_dataset.csv` contains only 175 URLs (35 test rows), where `has_https` alone strongly separates classes (`importance: 1.9091`). This is a small synthetic/curated dataset and does not represent real-world generalization. Additionally, `ml-service/requirements.txt` uses unpinned `>=` ranges.
- **Severity:** Critical
- **Affected File:** `ml-service/models/model_metadata.json`, `ml-service/training/train.py`, `ml-service/training/evaluate.py`, `ml-service/requirements.txt`
- **Required Correction:** Add duplicate/near-duplicate checking, stratified k-fold cross-validation, false-positive rate reporting, explicit `dataset_limitations` and `verification_status` metadata in `save_model.py`/`model_metadata.json`, pin compatible `scikit-learn`, `joblib`, `xgboost`, `pandas`, `numpy` versions in `requirements.txt`, and clearly document that real-world performance is unverified on large independent holdout corpora.
- **Verification Method:** Run training/evaluation pipeline and pytest suite; inspect generated `model_metadata.json`.
- **Final Status:** FIXED

### 6. Missing Database Migration System (Flyway)
- **Issue Description:** The repository uses raw SQL files (`database/schema.sql`, `database/migration_v2.sql`, `database/migration_v3.sql`) with no automated migration tool. `application-prod.yml` sets `ddl-auto: validate`, which will fail on a fresh database or schema drift unless migrations are applied manually.
- **Severity:** Critical
- **Affected File:** `backend/pom.xml`, `backend/src/main/resources/application.yml`, `backend/src/main/resources/application-prod.yml`, `backend/src/main/resources/db/migration/`
- **Required Correction:** Add `flyway-core` and `flyway-mysql` to `backend/pom.xml`, create versioned Flyway migrations (`V1__initial_schema.sql`, `V2__chat_and_notifications.sql` matching all 17 JPA entities and indexes/constraints), enable Flyway for `mysql`/`prod` profiles (and disable in `dev` H2 `create-drop` profile so existing H2 tests remain unaffected).
- **Verification Method:** Maven build and JPA/Flyway migration validation test.
- **Final Status:** FIXED

### 7. Unexpanded Variable Placeholder in `database/production_hardening.sql`
- **Issue Description:** `database/production_hardening.sql` uses `'${APP_DB_PASSWORD}'` and `'${MIGRATOR_DB_PASSWORD}'` and is mounted into `/docker-entrypoint-initdb.d/03-hardening.sql`. MySQL's Docker entrypoint executes `.sql` files directly without envsubst, which would set literal placeholder passwords.
- **Severity:** Critical
- **Affected File:** `database/production_hardening.sql`, `docker-compose.prod.yml`
- **Required Correction:** Remove `03-hardening.sql` from automatic `/docker-entrypoint-initdb.d/` execution in `docker-compose.prod.yml` (or convert to an `.sh` script that reads env vars safely) and document least-privilege user creation in `DEPLOYMENT.md`.
- **Verification Method:** Inspect `docker-compose.prod.yml` and `database/production_hardening.sql`.
- **Final Status:** FIXED

### 8. Production Error & Swagger Exposure
- **Issue Description:** `backend/src/main/resources/application.yml` sets `server.error.include-message: always` and `include-binding-errors: always`, and enables `springdoc` Swagger UI publicly in `SecurityConfig.java`. In production, this leaks internal error details and API schema publicly.
- **Severity:** High
- **Affected File:** `backend/src/main/resources/application.yml`, `backend/src/main/resources/application-prod.yml`, `backend/src/main/java/com/phishshield/config/SecurityConfig.java`
- **Required Correction:** Override `server.error.include-message: never`, `include-binding-errors: never`, `include-stacktrace: never`, and disable `springdoc.api-docs.enabled: false` / `springdoc.swagger-ui.enabled: false` in `application-prod.yml`.
- **Verification Method:** Inspect `application-prod.yml` and test error responses.
- **Final Status:** FIXED

### 9. ML Service Raw Exception Exposure, Missing `/ready`, Port Mismatch & Unbounded Uploads
- **Issue Description:** `ml-service/app/api/routes.py` includes `str(e)` in 500 JSON responses, lacks a `/ready` endpoint, reads uploaded image bytes without a size cap in `/ocr` and `/qr`, and `ml-service/app/config.py` defaults `APP_PORT` to `8001` while Docker/Compose use `8000`.
- **Severity:** High
- **Affected File:** `ml-service/app/api/routes.py`, `ml-service/app/config.py`
- **Required Correction:** Return generic sanitized error messages in 500 handlers (log details server-side), add `/ready` endpoint returning 503 if model is not loaded, enforce `MAX_UPLOAD_BYTES` (10MB) on `/ocr` and `/qr`, and align default `APP_PORT` to `8000`.
- **Verification Method:** Pytest tests for `/ready`, oversized upload rejection (413), and sanitized 500 responses.
- **Final Status:** FIXED

### 10. Graceful Shutdown & Timeouts Configuration
- **Issue Description:** `backend/src/main/resources/application.yml` lacks `server.shutdown: graceful` and `spring.lifecycle.timeout-per-shutdown-phase`, which can cause dropped in-flight requests during container restarts.
- **Severity:** High
- **Affected File:** `backend/src/main/resources/application.yml`
- **Required Correction:** Add `server.shutdown: graceful` and `spring.lifecycle.timeout-per-shutdown-phase: 20s`.
- **Verification Method:** Inspect `application.yml` and verify Spring Boot startup.
- **Final Status:** FIXED

### 11. Frontend Environment Templates & Nginx Upload Bounds
- **Issue Description:** `frontend/.env.development.example` and `frontend/.env.production.example` are missing, and `frontend/nginx.conf` lacks `client_max_body_size 10M` to match the backend's 10MB upload limit.
- **Severity:** Medium
- **Affected File:** `frontend/nginx.conf`, `frontend/.env.development.example`, `frontend/.env.production.example`
- **Required Correction:** Add `client_max_body_size 10M;` to `frontend/nginx.conf`, and create documented `frontend/.env.development.example` and `frontend/.env.production.example` with zero secrets.
- **Verification Method:** `npm run build` in `frontend/` and inspect Nginx config.
- **Final Status:** FIXED

### 12. Browser Extension Production Configuration & CORS
- **Issue Description:** `browser-extension/manifest.json`, `background.js`, and `popup.js` default to `http://localhost:8080`. Production deployment requires configuring the HTTPS backend URL in extension settings and matching `chrome-extension://<EXTENSION_ID>` in `CORS_ALLOWED_ORIGINS`.
- **Severity:** Medium
- **Affected File:** `browser-extension/README.md`, `DEPLOYMENT.md`, `.env.example`
- **Required Correction:** Document production backend URL configuration in extension popup settings and exact `chrome-extension://<id>` origin in backend `CORS_ALLOWED_ORIGINS`.
- **Verification Method:** Inspect extension code and run `node browser-extension/test_extension.js`.
- **Final Status:** FIXED

### 13. `.env` Secret Rotation Advisory
- **Issue Description:** Local `.env` (git-ignored) contains `GROQ_API_KEY` and `PRAHAR_API_KEY` previously shared in conversation history.
- **Severity:** High
- **Affected File:** `.env` (local, git-ignored)
- **Required Correction:** Keep `.env` git-ignored, ensure `.env.example` has empty placeholders only, and advise immediate key rotation before production go-live.
- **Verification Method:** `git status` and `git check-ignore -v .env`.
- **Final Status:** FIXED
