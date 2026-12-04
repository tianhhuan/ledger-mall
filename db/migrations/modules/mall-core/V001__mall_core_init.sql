SET time_zone = '+00:00';

CREATE TABLE IF NOT EXISTS mall_member (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    member_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    mobile VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    password_hash VARCHAR(255) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    nickname VARCHAR(100) NOT NULL,
    avatar_url VARCHAR(512) NULL,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'ACTIVE',
    register_channel VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'H5',
    ledger_account_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    token_version BIGINT UNSIGNED NOT NULL DEFAULT 1,
    last_login_at DATETIME(3) NULL,
    version BIGINT UNSIGNED NOT NULL DEFAULT 1,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_mall_member_no (member_no),
    UNIQUE KEY uk_mall_member_tenant_mobile (tenant_id, mobile),
    KEY idx_mall_member_tenant_status (tenant_id, status, id),
    CONSTRAINT ck_mall_member_status CHECK (status IN ('ACTIVE', 'FROZEN', 'DISABLED')),
    CONSTRAINT ck_mall_member_token_version CHECK (token_version >= 1),
    CONSTRAINT ck_mall_member_version CHECK (version >= 1)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS mall_member_identity (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    member_id BIGINT UNSIGNED NOT NULL,
    identity_type VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    identity_key VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_mall_identity_key (tenant_id, identity_type, identity_key),
    KEY idx_mall_identity_member (tenant_id, member_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS mall_merchant (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    merchant_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    merchant_name VARCHAR(128) NOT NULL,
    merchant_type VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'ACTIVE',
    ledger_account_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    version BIGINT UNSIGNED NOT NULL DEFAULT 1,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_mall_merchant_code (tenant_id, merchant_code),
    KEY idx_mall_merchant_tenant_status (tenant_id, status, id),
    CONSTRAINT ck_mall_merchant_type CHECK (merchant_type IN ('SELF_OPERATED', 'THIRD_PARTY')),
    CONSTRAINT ck_mall_merchant_status CHECK (status IN ('ACTIVE', 'FROZEN', 'CLOSED')),
    CONSTRAINT ck_mall_merchant_version CHECK (version >= 1)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

INSERT IGNORE INTO mall_merchant (id, tenant_id, merchant_code, merchant_name, merchant_type, status)
VALUES (1, 'default', 'SELF_DEFAULT', '平台自营', 'SELF_OPERATED', 'ACTIVE');
