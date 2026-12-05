SET time_zone = '+00:00';

CREATE TABLE IF NOT EXISTS mall_merchant_application (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    application_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    idempotency_key VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    merchant_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    merchant_name VARCHAR(128) NOT NULL,
    business_license_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    contact_name VARCHAR(64) NOT NULL,
    contact_mobile VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    settlement_bank_name VARCHAR(128) NOT NULL,
    settlement_bank_account_holder VARCHAR(128) NOT NULL,
    settlement_bank_account_masked VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    settlement_bank_account_cipher VARCHAR(512) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    owner_username VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    owner_password_hash VARCHAR(255) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    requested_commission_bps INT NOT NULL DEFAULT 500,
    status VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'SUBMITTED',
    approved_merchant_id BIGINT UNSIGNED NULL,
    reviewed_by BIGINT UNSIGNED NULL,
    reviewed_at DATETIME(3) NULL,
    review_remark VARCHAR(500) NULL,
    version BIGINT UNSIGNED NOT NULL DEFAULT 1,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_mall_m_app_no (tenant_id, application_no),
    UNIQUE KEY uk_mall_m_app_idem (tenant_id, idempotency_key),
    KEY idx_mall_m_app_status (tenant_id, status, id),
    CONSTRAINT chk_mall_m_app_bps CHECK (requested_commission_bps BETWEEN 0 AND 5000),
    CONSTRAINT chk_mall_m_app_status CHECK (status IN ('SUBMITTED', 'APPROVED', 'REJECTED') AND version >= 1)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS mall_merchant_profile (
    merchant_id BIGINT UNSIGNED NOT NULL,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    application_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    business_license_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    contact_name VARCHAR(64) NOT NULL,
    contact_mobile VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    settlement_bank_name VARCHAR(128) NOT NULL,
    settlement_bank_account_holder VARCHAR(128) NOT NULL,
    settlement_bank_account_masked VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    settlement_bank_account_cipher VARCHAR(512) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    default_commission_bps INT NOT NULL DEFAULT 500,
    min_withdraw_cents BIGINT NOT NULL DEFAULT 100,
    operate_status VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'ACTIVE',
    version BIGINT UNSIGNED NOT NULL DEFAULT 1,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (merchant_id),
    UNIQUE KEY uk_mall_m_profile_license (tenant_id, business_license_no),
    KEY idx_mall_m_profile_tenant_status (tenant_id, operate_status, merchant_id),
    CONSTRAINT chk_mall_m_profile_vals CHECK (
        default_commission_bps BETWEEN 0 AND 5000
        AND min_withdraw_cents >= 1
        AND operate_status IN ('ACTIVE', 'FROZEN', 'DISABLED')
        AND version >= 1
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS mall_merchant_operator (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    operator_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    merchant_id BIGINT UNSIGNED NOT NULL,
    username VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    password_hash VARCHAR(255) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    display_name VARCHAR(100) NOT NULL,
    mobile VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NULL,
    role_code VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'ACTIVE',
    token_version BIGINT UNSIGNED NOT NULL DEFAULT 1,
    last_login_at DATETIME(3) NULL,
    version BIGINT UNSIGNED NOT NULL DEFAULT 1,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_mall_m_op_no (tenant_id, operator_no),
    UNIQUE KEY uk_mall_m_op_username (tenant_id, username),
    KEY idx_mall_m_op_merchant (tenant_id, merchant_id, status, id),
    CONSTRAINT chk_mall_m_op_vals CHECK (
        role_code IN ('OWNER', 'OPERATOR', 'FINANCE')
        AND status IN ('ACTIVE', 'FROZEN', 'DISABLED')
        AND token_version >= 1
        AND version >= 1
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS mall_merchant_settlement (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    settlement_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    merchant_id BIGINT UNSIGNED NOT NULL,
    period_start DATETIME(3) NOT NULL,
    period_end DATETIME(3) NOT NULL,
    order_count INT NOT NULL DEFAULT 0,
    after_sale_count INT NOT NULL DEFAULT 0,
    gross_order_amount_cents BIGINT NOT NULL DEFAULT 0,
    commission_cents BIGINT NOT NULL DEFAULT 0,
    refund_clawback_cents BIGINT NOT NULL DEFAULT 0,
    net_settlement_cents BIGINT NOT NULL DEFAULT 0,
    ledger_balance_snapshot_cents BIGINT NOT NULL DEFAULT 0,
    status VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'GENERATED',
    withdrawal_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    confirmed_by BIGINT UNSIGNED NULL,
    confirmed_at DATETIME(3) NULL,
    paid_at DATETIME(3) NULL,
    version BIGINT UNSIGNED NOT NULL DEFAULT 1,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_mall_m_settle_no (tenant_id, settlement_no),
    KEY idx_mall_m_settle_merchant (tenant_id, merchant_id, status, id),
    CONSTRAINT chk_mall_m_settle_period CHECK (period_end > period_start),
    CONSTRAINT chk_mall_m_settle_vals CHECK (
        order_count >= 0
        AND after_sale_count >= 0
        AND status IN ('GENERATED', 'CONFIRMED', 'PAYOUT_PENDING', 'PAID', 'CANCELLED')
        AND version >= 1
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS mall_merchant_settlement_item (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    settlement_id BIGINT UNSIGNED NOT NULL,
    settlement_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    merchant_id BIGINT UNSIGNED NOT NULL,
    item_type VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    biz_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    order_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    gross_amount_cents BIGINT NOT NULL DEFAULT 0,
    platform_promo_cents BIGINT NOT NULL DEFAULT 0,
    commission_cents BIGINT NOT NULL DEFAULT 0,
    net_impact_cents BIGINT NOT NULL,
    biz_settled_at DATETIME(3) NOT NULL,
    active_flag TINYINT(1) NULL DEFAULT 1,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_mall_m_settle_item_active (tenant_id, item_type, biz_no, active_flag),
    KEY idx_mall_m_settle_item_settle (tenant_id, settlement_id, id),
    CONSTRAINT chk_mall_m_settle_item_vals CHECK (
        item_type IN ('ORDER', 'AFTER_SALE')
        AND (active_flag IS NULL OR active_flag = 1)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS mall_merchant_withdrawal (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    withdrawal_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    idempotency_key VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    merchant_id BIGINT UNSIGNED NOT NULL,
    settlement_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    amount_cents BIGINT NOT NULL,
    currency VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'CNY',
    bank_name VARCHAR(128) NOT NULL,
    bank_account_holder VARCHAR(128) NOT NULL,
    bank_account_masked VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    bank_account_cipher VARCHAR(512) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    status VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'PENDING_APPROVAL',
    ledger_hold_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    payout_channel VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NULL,
    payout_request_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    gateway_payout_no VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL,
    payout_ledger_tx_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    failed_reason VARCHAR(500) NULL,
    applied_by BIGINT UNSIGNED NOT NULL,
    reviewed_by BIGINT UNSIGNED NULL,
    reviewed_at DATETIME(3) NULL,
    paid_at DATETIME(3) NULL,
    version BIGINT UNSIGNED NOT NULL DEFAULT 1,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_mall_m_wd_no (tenant_id, withdrawal_no),
    UNIQUE KEY uk_mall_m_wd_idem (tenant_id, merchant_id, idempotency_key),
    UNIQUE KEY uk_mall_m_wd_req_no (tenant_id, payout_request_no),
    KEY idx_mall_m_wd_merchant (tenant_id, merchant_id, status, id),
    CONSTRAINT chk_mall_m_wd_amt CHECK (amount_cents > 0),
    CONSTRAINT chk_mall_m_wd_status CHECK (
        status IN ('PENDING_APPROVAL', 'PAYING', 'PAID', 'PAYOUT_FAILED', 'REJECTED', 'CANCELLED', 'FAILED')
        AND version >= 1
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS mall_merchant_withdrawal_log (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    withdrawal_id BIGINT UNSIGNED NOT NULL,
    withdrawal_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    from_status VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NULL,
    to_status VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    action VARCHAR(48) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    actor_type VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    actor_id BIGINT UNSIGNED NULL,
    remark VARCHAR(500) NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    KEY idx_mall_m_wd_log_wd (tenant_id, withdrawal_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
