SET time_zone = '+00:00';

CREATE TABLE IF NOT EXISTS mall_member_coupon_grant_batch (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    batch_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    idempotency_key VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    template_id BIGINT UNSIGNED NOT NULL,
    template_name VARCHAR(128) NOT NULL,
    target_type VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    remark VARCHAR(255) NULL,
    total_count INT NOT NULL DEFAULT 0,
    success_count INT NOT NULL DEFAULT 0,
    skipped_count INT NOT NULL DEFAULT 0,
    failed_count INT NOT NULL DEFAULT 0,
    pending_count INT NOT NULL DEFAULT 0,
    status VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'PENDING',
    created_by BIGINT UNSIGNED NOT NULL,
    audit_id BIGINT UNSIGNED NULL,
    version BIGINT UNSIGNED NOT NULL DEFAULT 1,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_mall_mcg_batch_no (tenant_id, batch_no),
    UNIQUE KEY uk_mall_mcg_idem (tenant_id, idempotency_key),
    KEY idx_mall_mcg_tenant (tenant_id, id DESC),
    CONSTRAINT chk_mall_mcg_counts CHECK (
        total_count >= 0 AND success_count >= 0 AND skipped_count >= 0
        AND failed_count >= 0 AND pending_count >= 0
        AND success_count + skipped_count + failed_count + pending_count <= total_count
    ),
    CONSTRAINT chk_mall_mcg_status CHECK (
        status IN ('PENDING', 'PROCESSING', 'COMPLETED', 'PARTIAL_FAILED', 'FAILED')
        AND target_type IN ('MEMBERS', 'TAG', 'GROUP', 'ALL')
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS mall_member_coupon_grant_item (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    batch_id BIGINT UNSIGNED NOT NULL,
    batch_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    member_id BIGINT UNSIGNED NOT NULL,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'PENDING',
    coupon_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    reason_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    reason_message VARCHAR(500) NULL,
    attempts INT NOT NULL DEFAULT 0,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_mall_mcg_item_member (tenant_id, batch_id, member_id),
    KEY idx_mall_mcg_item_status (tenant_id, batch_id, status, id),
    CONSTRAINT chk_mall_mcg_item_status CHECK (
        status IN ('PENDING', 'PROCESSING', 'SUCCESS', 'SKIPPED', 'FAILED')
        AND attempts >= 0
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
