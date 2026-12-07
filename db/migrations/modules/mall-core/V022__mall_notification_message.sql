SET time_zone = '+00:00';

CREATE TABLE mall_notification_message (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    recipient_realm VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    recipient_id BIGINT UNSIGNED NOT NULL,
    event_type VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    biz_no VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    title VARCHAR(200) NOT NULL,
    content VARCHAR(1000) NOT NULL,
    payload_json JSON NULL,
    idempotency_key VARCHAR(160) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    read_at DATETIME(3) NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    CONSTRAINT ck_mall_notif_realm CHECK (recipient_realm IN ('mall', 'merchant', 'admin')),
    UNIQUE KEY uk_mall_notif_idem (tenant_id, recipient_realm, recipient_id, idempotency_key),
    KEY idx_mall_notif_inbox (tenant_id, recipient_realm, recipient_id, read_at, created_at, id),
    KEY idx_mall_notif_type (tenant_id, recipient_realm, recipient_id, event_type, created_at, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
