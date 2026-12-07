SET time_zone = '+00:00';

-- 1. Extend mall_ops_slot to support HOT_SEARCH keywords
ALTER TABLE mall_ops_slot
    DROP CHECK chk_mall_ops_slot_vals,
    ADD CONSTRAINT chk_mall_ops_slot_vals CHECK (
        slot_type IN ('BANNER', 'KINGKONG', 'FEATURED', 'HOT_SEARCH')
        AND status IN ('ACTIVE', 'DISABLED')
        AND version >= 1
    );

-- 2. Full-index rebuild job table for Admin idempotent trigger & progress tracking
CREATE TABLE IF NOT EXISTS mall_search_rebuild_job (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    job_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    idempotency_key VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    engine VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    status VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'PENDING',
    total_count BIGINT NOT NULL DEFAULT 0,
    processed_count BIGINT NOT NULL DEFAULT 0,
    synced_count BIGINT NOT NULL DEFAULT 0,
    deleted_count BIGINT NOT NULL DEFAULT 0,
    failed_count BIGINT NOT NULL DEFAULT 0,
    last_spu_id BIGINT UNSIGNED NOT NULL DEFAULT 0,
    last_error VARCHAR(500) NULL,
    triggered_by BIGINT UNSIGNED NULL,
    started_at DATETIME(3) NULL,
    finished_at DATETIME(3) NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_mall_search_rebuild_no (tenant_id, job_no),
    UNIQUE KEY uk_mall_search_rebuild_idem (tenant_id, idempotency_key),
    KEY idx_mall_search_rebuild_status (tenant_id, status, created_at DESC, id DESC),
    CONSTRAINT chk_mall_search_rebuild_vals CHECK (
        status IN ('PENDING', 'RUNNING', 'COMPLETED', 'FAILED')
        AND total_count >= 0
        AND processed_count >= 0
        AND synced_count >= 0
        AND deleted_count >= 0
        AND failed_count >= 0
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
