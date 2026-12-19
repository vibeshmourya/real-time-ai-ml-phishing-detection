-- =============================================================================
-- Prahar 2.0 - Flyway V1 Initial Schema (MySQL 8.0+ / Hibernate 6 Validated)
-- Matches all 17 JPA entities, constraints, and indexes.
-- =============================================================================

CREATE TABLE IF NOT EXISTS roles (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    name VARCHAR(50) NOT NULL UNIQUE,
    description VARCHAR(255),
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS users (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    username VARCHAR(50) NOT NULL UNIQUE,
    email VARCHAR(100) NOT NULL UNIQUE,
    password_hash VARCHAR(255) NOT NULL,
    full_name VARCHAR(100),
    role_id BIGINT NOT NULL,
    is_active BOOLEAN DEFAULT TRUE,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    CONSTRAINT fk_users_role FOREIGN KEY (role_id) REFERENCES roles (id) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE INDEX idx_users_email ON users(email);
CREATE INDEX idx_users_username ON users(username);

CREATE TABLE IF NOT EXISTS url_scans (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NULL,
    url TEXT NOT NULL,
    normalized_url VARCHAR(1024) NOT NULL,
    domain VARCHAR(255) NOT NULL,
    scan_type VARCHAR(30) NOT NULL DEFAULT 'URL',
    risk_score INT NOT NULL DEFAULT 0,
    risk_level VARCHAR(30) NOT NULL DEFAULT 'SAFE',
    threat_category VARCHAR(60) NOT NULL DEFAULT 'BENIGN',
    status VARCHAR(30) NOT NULL DEFAULT 'COMPLETED',
    client_ip VARCHAR(64),
    user_agent VARCHAR(512),
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    CONSTRAINT fk_scans_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE SET NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE INDEX idx_url_scans_domain ON url_scans(domain);
CREATE INDEX idx_url_scans_risk_level ON url_scans(risk_level);
CREATE INDEX idx_url_scans_threat_cat ON url_scans(threat_category);
CREATE INDEX idx_url_scans_created_at ON url_scans(created_at);
CREATE INDEX idx_url_scans_user_id ON url_scans(user_id);

CREATE TABLE IF NOT EXISTS threat_detections (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    scan_id BIGINT NOT NULL UNIQUE,
    threat_category VARCHAR(60) NOT NULL,
    confidence_score DOUBLE NOT NULL DEFAULT 0.0,
    explanation_summary TEXT,
    recommended_actions TEXT,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_detections_scan FOREIGN KEY (scan_id) REFERENCES url_scans (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE INDEX idx_detections_scan_id ON threat_detections(scan_id);

CREATE TABLE IF NOT EXISTS threat_indicators (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    detection_id BIGINT NOT NULL,
    indicator_type VARCHAR(30) NOT NULL,
    indicator_name VARCHAR(100) NOT NULL,
    description TEXT NOT NULL,
    severity VARCHAR(20) NOT NULL DEFAULT 'MEDIUM',
    rule_triggered VARCHAR(100),
    weight DOUBLE NOT NULL DEFAULT 1.0,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_indicators_detection FOREIGN KEY (detection_id) REFERENCES threat_detections (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE INDEX idx_indicators_detection_id ON threat_indicators(detection_id);

CREATE TABLE IF NOT EXISTS model_predictions (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    scan_id BIGINT NOT NULL UNIQUE,
    model_name VARCHAR(100) NOT NULL,
    model_version VARCHAR(50) NOT NULL,
    phishing_probability DOUBLE NOT NULL DEFAULT 0.0,
    lexical_score DOUBLE NOT NULL DEFAULT 0.0,
    domain_score DOUBLE NOT NULL DEFAULT 0.0,
    rule_score DOUBLE NOT NULL DEFAULT 0.0,
    explanation_json TEXT,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_predictions_scan FOREIGN KEY (scan_id) REFERENCES url_scans (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE INDEX idx_predictions_scan_id ON model_predictions(scan_id);

CREATE TABLE IF NOT EXISTS user_reports (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NULL,
    url TEXT NOT NULL,
    normalized_url VARCHAR(1024) NOT NULL,
    threat_category VARCHAR(60) NOT NULL DEFAULT 'UNKNOWN',
    description TEXT NOT NULL,
    reporter_email VARCHAR(100),
    scan_id BIGINT NULL,
    status VARCHAR(30) NOT NULL DEFAULT 'PENDING',
    admin_notes TEXT,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    CONSTRAINT fk_reports_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE SET NULL,
    CONSTRAINT fk_reports_scan FOREIGN KEY (scan_id) REFERENCES url_scans (id) ON DELETE SET NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE INDEX idx_reports_status ON user_reports(status);
CREATE INDEX idx_reports_created_at ON user_reports(created_at);

CREATE TABLE IF NOT EXISTS prevention_content (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    threat_category VARCHAR(60) NOT NULL,
    title VARCHAR(150) NOT NULL,
    short_explanation TEXT NOT NULL,
    attack_mechanism TEXT NOT NULL,
    why_it_matters TEXT NOT NULL,
    immediate_actions TEXT NOT NULL,
    checklist_json TEXT,
    video_url VARCHAR(500),
    audio_url VARCHAR(500),
    language_code VARCHAR(10) NOT NULL DEFAULT 'en',
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    CONSTRAINT uq_cat_lang UNIQUE (threat_category, language_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE INDEX idx_prevention_cat_lang ON prevention_content(threat_category, language_code);

CREATE TABLE IF NOT EXISTS security_alerts (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    title VARCHAR(150) NOT NULL,
    alert_type VARCHAR(30) NOT NULL DEFAULT 'ADVISORY',
    severity VARCHAR(20) NOT NULL DEFAULT 'WARNING',
    message TEXT NOT NULL,
    target_audience VARCHAR(50) NOT NULL DEFAULT 'ALL',
    is_active BOOLEAN DEFAULT TRUE,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    expires_at TIMESTAMP NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE INDEX idx_alerts_active ON security_alerts(is_active);

CREATE TABLE IF NOT EXISTS feedback (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    scan_id BIGINT NOT NULL,
    user_id BIGINT NULL,
    feedback_type VARCHAR(30) NOT NULL,
    comments TEXT,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_feedback_scan FOREIGN KEY (scan_id) REFERENCES url_scans (id) ON DELETE CASCADE,
    CONSTRAINT fk_feedback_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE SET NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS audit_logs (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NULL,
    action VARCHAR(100) NOT NULL,
    resource_type VARCHAR(100),
    resource_id VARCHAR(100),
    ip_address VARCHAR(64),
    user_agent VARCHAR(512),
    details TEXT,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_audit_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE SET NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE INDEX idx_audit_created_at ON audit_logs(created_at);
CREATE INDEX idx_audit_action ON audit_logs(action);

CREATE TABLE IF NOT EXISTS financial_transactions (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    transaction_date_time DATETIME(6) NOT NULL,
    amount DECIMAL(12, 2) NOT NULL,
    currency VARCHAR(10) NOT NULL DEFAULT 'INR',
    direction VARCHAR(20) NOT NULL,
    transaction_type VARCHAR(30) NOT NULL DEFAULT 'UPI',
    category VARCHAR(40) NOT NULL DEFAULT 'OTHER',
    source_institution VARCHAR(100),
    masked_account VARCHAR(50),
    merchant VARCHAR(150),
    transaction_reference VARCHAR(100),
    import_source VARCHAR(30) NOT NULL DEFAULT 'MANUAL',
    status VARCHAR(30) NOT NULL DEFAULT 'CONFIRMED',
    flag_reason VARCHAR(255),
    notes TEXT,
    duplicate_fingerprint VARCHAR(64) NOT NULL,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    CONSTRAINT fk_transactions_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE,
    CONSTRAINT uq_user_fingerprint UNIQUE (user_id, duplicate_fingerprint)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE INDEX idx_transactions_user ON financial_transactions(user_id);
CREATE INDEX idx_transactions_date ON financial_transactions(transaction_date_time);
CREATE INDEX idx_transactions_category ON financial_transactions(category);
CREATE INDEX idx_transactions_status ON financial_transactions(status);
CREATE INDEX idx_transactions_direction ON financial_transactions(direction);

CREATE TABLE IF NOT EXISTS fraud_incidents (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    incident_type VARCHAR(50) NOT NULL,
    title VARCHAR(150) NOT NULL,
    description TEXT,
    incident_date_time DATETIME(6) NOT NULL,
    amount_involved DECIMAL(12, 2),
    currency VARCHAR(10) DEFAULT 'INR',
    severity VARCHAR(30) NOT NULL DEFAULT 'MEDIUM',
    source_scan_id BIGINT,
    related_transaction_ids VARCHAR(255),
    bank_or_provider_contacted VARCHAR(100),
    complaint_reference VARCHAR(100),
    bank_ticket_reference VARCHAR(100),
    status VARCHAR(40) NOT NULL DEFAULT 'ACTION_REQUIRED',
    actions_checklist_json TEXT,
    timeline_json TEXT,
    evidence_notes TEXT,
    next_follow_up_date DATE,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    CONSTRAINT fk_incidents_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE INDEX idx_incidents_user ON fraud_incidents(user_id);
CREATE INDEX idx_incidents_type ON fraud_incidents(incident_type);
CREATE INDEX idx_incidents_status ON fraud_incidents(status);
CREATE INDEX idx_incidents_severity ON fraud_incidents(severity);
CREATE INDEX idx_incidents_date ON fraud_incidents(incident_date_time);

CREATE TABLE IF NOT EXISTS chat_conversations (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    title VARCHAR(150) NOT NULL DEFAULT 'New Conversation',
    is_pinned BOOLEAN DEFAULT FALSE,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    CONSTRAINT fk_chat_conversations_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE INDEX idx_chat_conversations_user ON chat_conversations(user_id);
CREATE INDEX idx_chat_conversations_updated ON chat_conversations(updated_at);

CREATE TABLE IF NOT EXISTS chat_messages (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    conversation_id BIGINT NOT NULL,
    role VARCHAR(20) NOT NULL,
    content TEXT NOT NULL,
    provider VARCHAR(50),
    is_live_ai BOOLEAN DEFAULT FALSE,
    intent VARCHAR(50),
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_chat_messages_conv FOREIGN KEY (conversation_id) REFERENCES chat_conversations (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE INDEX idx_chat_messages_conv ON chat_messages(conversation_id);
CREATE INDEX idx_chat_messages_created ON chat_messages(created_at);

CREATE TABLE IF NOT EXISTS user_notifications (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    title VARCHAR(150) NOT NULL,
    message TEXT NOT NULL,
    notification_type VARCHAR(40) NOT NULL DEFAULT 'SCAN_ALERT',
    severity VARCHAR(20) NOT NULL DEFAULT 'MEDIUM',
    is_read BOOLEAN NOT NULL DEFAULT FALSE,
    read_at DATETIME(6),
    related_scan_id BIGINT,
    related_incident_id BIGINT,
    idempotency_key VARCHAR(120),
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_notifications_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE INDEX idx_notifications_user_read ON user_notifications(user_id, is_read);
CREATE INDEX idx_notifications_user_created ON user_notifications(user_id, created_at);
CREATE INDEX idx_notifications_idempotency ON user_notifications(user_id, idempotency_key);

CREATE TABLE IF NOT EXISTS notification_preferences (
    user_id BIGINT PRIMARY KEY,
    in_app_enabled BOOLEAN NOT NULL DEFAULT TRUE,
    email_enabled BOOLEAN NOT NULL DEFAULT FALSE,
    browser_enabled BOOLEAN NOT NULL DEFAULT TRUE,
    min_severity VARCHAR(20) NOT NULL DEFAULT 'MEDIUM',
    scan_alerts_enabled BOOLEAN NOT NULL DEFAULT TRUE,
    incident_alerts_enabled BOOLEAN NOT NULL DEFAULT TRUE,
    system_advisories_enabled BOOLEAN NOT NULL DEFAULT TRUE,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    CONSTRAINT fk_pref_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

