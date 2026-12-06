SET time_zone = '+00:00';

ALTER TABLE mall_merchant_profile
    ADD COLUMN product_audit_exempt TINYINT(1) NOT NULL DEFAULT 0 AFTER operate_status,
    ADD COLUMN settlement_delay_days INT NULL DEFAULT NULL AFTER product_audit_exempt,
    ADD CONSTRAINT chk_mall_m_profile_s2 CHECK (
        product_audit_exempt IN (0, 1)
        AND (settlement_delay_days IS NULL OR (settlement_delay_days >= 0 AND settlement_delay_days <= 90))
    );

CREATE TABLE IF NOT EXISTS mall_merchant_category (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    merchant_id BIGINT UNSIGNED NOT NULL,
    parent_id BIGINT UNSIGNED NOT NULL DEFAULT 0,
    name VARCHAR(100) NOT NULL,
    level TINYINT UNSIGNED NOT NULL,
    sort_order INT NOT NULL DEFAULT 0,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'ACTIVE',
    version BIGINT UNSIGNED NOT NULL DEFAULT 1,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    KEY idx_mall_m_cat_merchant (tenant_id, merchant_id, parent_id, sort_order, id),
    CONSTRAINT chk_mall_m_cat_level CHECK (level IN (1, 2)),
    CONSTRAINT chk_mall_m_cat_status CHECK (status IN ('ACTIVE', 'DISABLED') AND version >= 1)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS mall_merchant_spu_category (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    merchant_id BIGINT UNSIGNED NOT NULL,
    spu_id BIGINT UNSIGNED NOT NULL,
    merchant_category_id BIGINT UNSIGNED NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_mall_m_spu_cat (tenant_id, spu_id, merchant_category_id),
    KEY idx_mall_m_spu_cat_cat (tenant_id, merchant_category_id, spu_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS mall_merchant_deposit_log (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    merchant_id BIGINT UNSIGNED NOT NULL,
    change_type VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    delta_cents BIGINT NOT NULL,
    balance_after_cents BIGINT NOT NULL,
    ledger_tx_id BIGINT NULL,
    idempotency_key VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    operator_id BIGINT UNSIGNED NULL,
    remark VARCHAR(500) NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_mall_m_deposit_idem (tenant_id, idempotency_key),
    KEY idx_mall_m_deposit_merchant (tenant_id, merchant_id, created_at DESC, id DESC),
    CONSTRAINT chk_mall_m_deposit_type CHECK (change_type IN ('PAY', 'REFUND', 'FORFEIT')),
    CONSTRAINT chk_mall_m_deposit_bal CHECK (balance_after_cents >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
