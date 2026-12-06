SET time_zone = '+00:00';

ALTER TABLE mall_pay_order
    ADD COLUMN trade_type VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NULL AFTER pay_channel,
    ADD COLUMN gateway_order_no VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL AFTER gateway_trade_no,
    ADD COLUMN pay_url VARCHAR(1024) NULL AFTER gateway_order_no,
    ADD COLUMN payment_params_json JSON NULL AFTER pay_url,
    ADD COLUMN last_queried_at DATETIME(3) NULL AFTER close_reason;

ALTER TABLE mall_after_sale
    ADD COLUMN refund_channel VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NULL AFTER refund_no,
    ADD COLUMN refund_status_detail VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NULL AFTER gateway_refund_no,
    ADD COLUMN refund_failed_reason VARCHAR(500) NULL AFTER refund_status_detail,
    ADD COLUMN last_refund_queried_at DATETIME(3) NULL AFTER refund_failed_reason,
    ADD KEY idx_mall_as_status_updated (tenant_id, status, updated_at, id),
    ADD CONSTRAINT chk_mall_as_refund_detail CHECK (
        refund_status_detail IS NULL
        OR refund_status_detail IN ('SUCCEEDED', 'PENDING', 'UNKNOWN', 'FAILED')
    );

CREATE TABLE IF NOT EXISTS mall_payment_channel_config (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    channel_code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    display_name VARCHAR(64) NOT NULL,
    enabled TINYINT(1) NOT NULL DEFAULT 1,
    remark VARCHAR(255) NULL,
    updated_by BIGINT UNSIGNED NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_mall_pay_ch_cfg (tenant_id, channel_code),
    CONSTRAINT chk_mall_pay_ch_cfg_enabled CHECK (enabled IN (0, 1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

INSERT INTO mall_payment_channel_config (tenant_id, channel_code, display_name, enabled, remark)
VALUES
    ('default', 'MOCK_GATEWAY', 'Mock 网关支付', 1, '默认内置签名回调通道'),
    ('default', 'LEDGER_BALANCE', '账本余额支付', 1, '站内买家账本余额直付'),
    ('default', 'WECHAT_PAY', '微信支付 V3', 1, 'Native / H5 / JSAPI 通道'),
    ('default', 'ALIPAY', '支付宝 RSA2', 1, 'PC / WAP / 当面付通道')
ON DUPLICATE KEY UPDATE channel_code = VALUES(channel_code);

CREATE TABLE IF NOT EXISTS mall_payment_callback_log (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    callback_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    channel_code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    event_type VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    event_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL,
    biz_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    gateway_trade_no VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL,
    verify_status VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    process_status VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    raw_headers_json JSON NULL,
    raw_body MEDIUMTEXT NULL,
    decrypted_payload MEDIUMTEXT NULL,
    error_message VARCHAR(500) NULL,
    received_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    processed_at DATETIME(3) NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_mall_pay_cb_no (tenant_id, callback_no),
    UNIQUE KEY uk_mall_pay_cb_event (tenant_id, channel_code, event_type, event_id),
    KEY idx_mall_pay_cb_biz (tenant_id, biz_no, id),
    KEY idx_mall_pay_cb_created (tenant_id, created_at DESC, id DESC),
    CONSTRAINT chk_mall_pay_cb_evt_type CHECK (event_type IN ('PAY', 'REFUND', 'PAYOUT')),
    CONSTRAINT chk_mall_pay_cb_verify CHECK (
        verify_status IN ('VERIFIED', 'SIGNATURE_FAILED', 'DECRYPT_FAILED', 'PARSE_FAILED')
    ),
    CONSTRAINT chk_mall_pay_cb_proc CHECK (
        process_status IN ('RECEIVED', 'PROCESSED', 'DUPLICATE_IGNORED', 'FAILED')
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS mall_channel_bill_batch (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    batch_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    channel_code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    bill_date DATE NOT NULL,
    bill_type VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'ALL',
    status VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    channel_trade_count INT NOT NULL DEFAULT 0,
    channel_paid_total_cents BIGINT NOT NULL DEFAULT 0,
    channel_refund_total_cents BIGINT NOT NULL DEFAULT 0,
    channel_fee_total_cents BIGINT NOT NULL DEFAULT 0,
    ledger_clearing_total_cents BIGINT NOT NULL DEFAULT 0,
    ledger_refund_total_cents BIGINT NOT NULL DEFAULT 0,
    matched_count INT NOT NULL DEFAULT 0,
    discrepancy_count INT NOT NULL DEFAULT 0,
    detail_json JSON NULL,
    error_message VARCHAR(500) NULL,
    reconciled_at DATETIME(3) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_mall_ch_bill_batch_no (tenant_id, batch_no),
    UNIQUE KEY uk_mall_ch_bill_date (tenant_id, channel_code, bill_date, bill_type),
    KEY idx_mall_ch_bill_created (tenant_id, bill_date DESC, id DESC),
    CONSTRAINT chk_mall_ch_bill_type CHECK (bill_type IN ('ALL', 'TRADE', 'REFUND')),
    CONSTRAINT chk_mall_ch_bill_status CHECK (status IN ('RECONCILED', 'DISCREPANCY', 'FAILED')),
    CONSTRAINT chk_mall_ch_bill_counts CHECK (
        channel_trade_count >= 0
        AND channel_paid_total_cents >= 0
        AND channel_refund_total_cents >= 0
        AND channel_fee_total_cents >= 0
        AND ledger_clearing_total_cents >= 0
        AND ledger_refund_total_cents >= 0
        AND matched_count >= 0
        AND discrepancy_count >= 0
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS mall_channel_bill_item (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    batch_id BIGINT UNSIGNED NOT NULL,
    batch_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    channel_code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    bill_date DATE NOT NULL,
    trade_type VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    biz_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    gateway_trade_no VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL,
    channel_amount_cents BIGINT NOT NULL DEFAULT 0,
    channel_fee_cents BIGINT NOT NULL DEFAULT 0,
    local_amount_cents BIGINT NOT NULL DEFAULT 0,
    reconcile_status VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    discrepancy_reason VARCHAR(500) NULL,
    trade_time DATETIME(3) NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    KEY idx_mall_ch_bill_item_batch (tenant_id, batch_no, reconcile_status, id),
    KEY idx_mall_ch_bill_item_biz (tenant_id, biz_no),
    CONSTRAINT chk_mall_ch_bill_item_type CHECK (trade_type IN ('PAY', 'REFUND')),
    CONSTRAINT chk_mall_ch_bill_item_status CHECK (
        reconcile_status IN ('MATCHED', 'AMOUNT_MISMATCH', 'LOCAL_MISSING', 'CHANNEL_MISSING')
    ),
    CONSTRAINT chk_mall_ch_bill_item_amts CHECK (
        channel_amount_cents >= 0
        AND channel_fee_cents >= 0
        AND local_amount_cents >= 0
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
