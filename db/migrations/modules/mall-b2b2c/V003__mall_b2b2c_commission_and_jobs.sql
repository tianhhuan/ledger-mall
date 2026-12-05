SET time_zone = '+00:00';

CREATE TABLE IF NOT EXISTS mall_merchant_category_commission (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    merchant_id BIGINT UNSIGNED NOT NULL,
    category_id BIGINT UNSIGNED NOT NULL,
    commission_bps INT NOT NULL,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'ACTIVE',
    remark VARCHAR(255) NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_mall_m_cat_comm (merchant_id, category_id),
    KEY idx_mall_m_cat_comm_tenant (tenant_id, merchant_id, status),
    CONSTRAINT chk_mall_m_cat_comm_bps CHECK (commission_bps >= 0 AND commission_bps <= 5000),
    CONSTRAINT chk_mall_m_cat_comm_status CHECK (status IN ('ACTIVE', 'DISABLED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS mall_settlement_job_run (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    run_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    trigger_type VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    period_start DATETIME(3) NOT NULL,
    period_end DATETIME(3) NOT NULL,
    total_merchants INT NOT NULL DEFAULT 0,
    generated_count INT NOT NULL DEFAULT 0,
    skipped_empty_count INT NOT NULL DEFAULT 0,
    failed_count INT NOT NULL DEFAULT 0,
    detail_json JSON NULL,
    started_at DATETIME(3) NOT NULL,
    finished_at DATETIME(3) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_mall_settle_job_run_no (run_no),
    KEY idx_mall_settle_job_created (tenant_id, created_at DESC, id DESC),
    CONSTRAINT chk_mall_settle_job_trigger CHECK (trigger_type IN ('SCHEDULED', 'MANUAL')),
    CONSTRAINT chk_mall_settle_job_period CHECK (period_end > period_start),
    CONSTRAINT chk_mall_settle_job_counts CHECK (
        total_merchants >= 0
        AND generated_count >= 0
        AND skipped_empty_count >= 0
        AND failed_count >= 0
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
