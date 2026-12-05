SET time_zone = '+00:00';

CREATE TABLE IF NOT EXISTS mall_ops_reconcile_log (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    run_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    trigger_type VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    ledger_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    balanced TINYINT(1) NOT NULL,
    account_count INT NOT NULL DEFAULT 0,
    discrepancy_count INT NOT NULL DEFAULT 0,
    detail_json JSON NULL,
    started_at DATETIME(3) NOT NULL,
    finished_at DATETIME(3) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_mall_ops_rec_run_no (run_no),
    KEY idx_mall_ops_rec_created (created_at DESC, id DESC),
    CONSTRAINT chk_mall_ops_rec_trigger CHECK (trigger_type IN ('SCHEDULED', 'MANUAL')),
    CONSTRAINT chk_mall_ops_rec_balanced CHECK (balanced IN (0, 1)),
    CONSTRAINT chk_mall_ops_rec_counts CHECK (account_count >= 0 AND discrepancy_count >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
