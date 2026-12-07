SET time_zone = '+00:00';

CREATE TABLE mall_risk_blacklist (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    dimension VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    target_value VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    reason VARCHAR(255) NOT NULL,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'ACTIVE',
    effective_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    expires_at DATETIME(3) NULL,
    created_by BIGINT UNSIGNED NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    CONSTRAINT ck_mall_risk_bl_dim CHECK (dimension IN ('IP', 'MOBILE', 'MEMBER_ID')),
    CONSTRAINT ck_mall_risk_bl_status CHECK (status IN ('ACTIVE', 'DISABLED')),
    UNIQUE KEY uk_mall_risk_bl_target (tenant_id, dimension, target_value),
    KEY idx_mall_risk_bl_query (tenant_id, dimension, status, expires_at, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE mall_risk_config (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    register_captcha_enabled BOOLEAN NOT NULL DEFAULT FALSE,
    seckill_captcha_enabled BOOLEAN NOT NULL DEFAULT FALSE,
    login_fail_captcha_threshold INT UNSIGNED NOT NULL DEFAULT 3,
    login_fail_window_seconds INT UNSIGNED NOT NULL DEFAULT 900,
    captcha_ttl_seconds INT UNSIGNED NOT NULL DEFAULT 300,
    updated_by BIGINT UNSIGNED NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_mall_risk_config_tenant (tenant_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
