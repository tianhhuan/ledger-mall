SET time_zone = '+00:00';

CREATE TABLE IF NOT EXISTS mall_merchant_payout_account (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    account_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    merchant_id BIGINT UNSIGNED NOT NULL,
    channel_type VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    account_name VARCHAR(128) NOT NULL,
    account_holder VARCHAR(128) NOT NULL,
    account_identifier_masked VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    account_identifier_cipher VARCHAR(512) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    extra_meta_json JSON NULL,
    is_default TINYINT(1) NOT NULL DEFAULT 0,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'ACTIVE',
    version BIGINT UNSIGNED NOT NULL DEFAULT 1,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_mall_m_pa_no (tenant_id, account_no),
    KEY idx_mall_m_pa_merchant (tenant_id, merchant_id, status, id),
    CONSTRAINT chk_mall_m_pa_channel CHECK (
        channel_type IN ('BANK_CARD', 'WECHAT_TRANSFER', 'ALIPAY_TRANSFER')
    ),
    CONSTRAINT chk_mall_m_pa_default CHECK (is_default IN (0, 1)),
    CONSTRAINT chk_mall_m_pa_status CHECK (status IN ('ACTIVE', 'DISABLED') AND version >= 1)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

ALTER TABLE mall_merchant_withdrawal
    ADD COLUMN payout_account_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL AFTER settlement_no,
    ADD COLUMN payout_outcome_status VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NULL AFTER gateway_payout_no,
    ADD COLUMN last_queried_at DATETIME(3) NULL AFTER paid_at,
    DROP CHECK chk_mall_m_wd_status,
    ADD CONSTRAINT chk_mall_m_wd_status CHECK (
        status IN (
            'PENDING_APPROVAL', 'PAYING', 'WAIT_USER_CONFIRM', 'PAID',
            'PAYOUT_FAILED', 'REJECTED', 'CANCELLED', 'FAILED'
        )
        AND version >= 1
    ),
    ADD CONSTRAINT chk_mall_m_wd_outcome CHECK (
        payout_outcome_status IS NULL
        OR payout_outcome_status IN ('SUCCEEDED', 'PENDING', 'UNKNOWN', 'FAILED')
    );

CREATE TABLE IF NOT EXISTS mall_merchant_payout_attempt (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    withdrawal_id BIGINT UNSIGNED NOT NULL,
    withdrawal_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    payout_request_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    attempt_no INT NOT NULL,
    payout_channel VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    outcome_status VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    sub_status VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NULL,
    gateway_payout_no VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL,
    failure_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    failure_reason VARCHAR(500) NULL,
    raw_response MEDIUMTEXT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_mall_m_pa_req_no (tenant_id, payout_request_no),
    KEY idx_mall_m_pa_wd (tenant_id, withdrawal_no, attempt_no, id),
    CONSTRAINT chk_mall_m_pa_attempt_no CHECK (attempt_no >= 1),
    CONSTRAINT chk_mall_m_pa_outcome CHECK (
        outcome_status IN ('SUCCEEDED', 'PENDING', 'UNKNOWN', 'FAILED')
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
