SET time_zone = '+00:00';

CREATE TABLE IF NOT EXISTS mall_merchant_debt_log (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    merchant_id BIGINT NOT NULL,
    change_type VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    delta_cents BIGINT NOT NULL,
    balance_after_cents BIGINT NOT NULL,
    ref_type VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    ref_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    idempotency_key VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    operator_id BIGINT NULL,
    remark VARCHAR(255) NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_mall_m_debt_idem (idempotency_key),
    KEY idx_mall_m_debt_merchant_time (merchant_id, created_at DESC, id DESC),
    CONSTRAINT chk_mall_m_debt_type CHECK (
        change_type IN ('ARBITRATION_ADVANCE', 'SETTLEMENT_AUTO_OFFSET', 'OFFLINE_REPAY')
    ),
    CONSTRAINT chk_mall_m_debt_balance CHECK (balance_after_cents >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

ALTER TABLE mall_merchant_settlement
    ADD COLUMN debt_advance_cents BIGINT NOT NULL DEFAULT 0 AFTER refund_clawback_cents,
    ADD COLUMN debt_offset_cents BIGINT NOT NULL DEFAULT 0 AFTER debt_advance_cents,
    ADD COLUMN debt_balance_snapshot_cents BIGINT NOT NULL DEFAULT 0 AFTER ledger_balance_snapshot_cents,
    ADD CONSTRAINT chk_mall_m_settle_debt_vals CHECK (
        debt_advance_cents >= 0
        AND debt_offset_cents >= 0
        AND debt_balance_snapshot_cents >= 0
    );
