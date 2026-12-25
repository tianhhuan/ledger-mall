SET time_zone = '+00:00';

-- Short-lived pickup verification credentials; only hashes are persisted, never plaintext token/short code.
CREATE TABLE IF NOT EXISTS mall_pickup_credential (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    order_id BIGINT UNSIGNED NOT NULL,
    order_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    store_id BIGINT UNSIGNED NOT NULL,
    member_id BIGINT UNSIGNED NOT NULL,
    token_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    short_code_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    short_code_salt VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'ACTIVE',
    attempts INT NOT NULL DEFAULT 0,
    max_attempts INT NOT NULL DEFAULT 5,
    expires_at DATETIME(3) NOT NULL,
    used_at DATETIME(3) NULL,
    used_by_staff_id BIGINT UNSIGNED NULL,
    used_by_operator_id BIGINT UNSIGNED NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_mall_pickup_cred_token (tenant_id, token_hash),
    KEY idx_mall_pickup_cred_order (tenant_id, order_no, status, id),
    KEY idx_mall_pickup_cred_store (tenant_id, store_id, status, expires_at),
    CONSTRAINT chk_mall_pickup_cred_vals CHECK (
        status IN ('ACTIVE', 'USED', 'EXPIRED', 'REVOKED')
        AND attempts >= 0
        AND max_attempts > 0
        AND expires_at > created_at
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- Verification audit logs never store plaintext credential token or short code.
CREATE TABLE IF NOT EXISTS mall_pickup_verify_log (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    store_id BIGINT UNSIGNED NOT NULL DEFAULT 0,
    staff_id BIGINT UNSIGNED NULL,
    operator_id BIGINT UNSIGNED NULL,
    order_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    credential_id BIGINT UNSIGNED NULL,
    action VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    result VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    reason_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    channel VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    KEY idx_mall_pickup_log_store (tenant_id, store_id, id DESC),
    KEY idx_mall_pickup_log_staff (tenant_id, operator_id, result, created_at),
    KEY idx_mall_pickup_log_order (tenant_id, order_no, id),
    CONSTRAINT chk_mall_pickup_log_vals CHECK (
        action IN ('LOOKUP', 'CONFIRM')
        AND result IN ('SUCCESS', 'FAILED')
        AND channel IN ('QR', 'SHORT_CODE')
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

INSERT INTO mall_notification_template (
    tenant_id, event_type, channel, enabled, title_template, content_template,
    sms_template_code, sign_name, webhook_target, remark
) VALUES
    ('default', 'PICKUP_VERIFIED', 'IN_APP', TRUE,
     '自提核销完成通知',
     '您的自提订单 {{orderNo}} 已在门店【{{storeName}}】完成核销，感谢惠顾。',
     NULL, NULL, NULL, '门店自提核销完成站内信通知')
ON DUPLICATE KEY UPDATE id = mall_notification_template.id;
