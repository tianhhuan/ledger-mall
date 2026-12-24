SET time_zone = '+00:00';

ALTER TABLE mall_b2c_points_ledger
    DROP CHECK chk_b2c_points_type,
    ADD CONSTRAINT chk_b2c_points_type CHECK (
        change_type IN (
            'ORDER_EARN',
            'AFTERSALE_CLAWBACK',
            'COUPON_REDEEM',
            'ADMIN_ADJUST',
            'ORDER_DEDUCT',
            'ORDER_DEDUCT_REFUND',
            'CHECKIN_REWARD'
        )
        AND balance_after >= 0
    );

CREATE TABLE IF NOT EXISTS mall_b2c_checkin_rule (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    timezone VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'Asia/Shanghai',
    base_points BIGINT NOT NULL DEFAULT 10,
    cycle_days INT NOT NULL DEFAULT 7,
    cycle_bonus_points BIGINT NOT NULL DEFAULT 0,
    effective_from DATETIME(3) NOT NULL,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'ACTIVE',
    created_by BIGINT UNSIGNED NULL,
    version BIGINT UNSIGNED NOT NULL DEFAULT 1,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    KEY idx_mall_b2c_checkin_rule_tenant (tenant_id, status, effective_from DESC, id DESC),
    CONSTRAINT chk_mall_b2c_checkin_rule_vals CHECK (
        base_points >= 0
        AND cycle_bonus_points >= 0
        AND cycle_days BETWEEN 1 AND 365
        AND status IN ('ACTIVE', 'DISABLED')
        AND version >= 1
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS mall_b2c_checkin_record (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    member_id BIGINT UNSIGNED NOT NULL,
    business_date DATE NOT NULL,
    timezone VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    rule_id BIGINT UNSIGNED NOT NULL,
    cycle_day INT NOT NULL DEFAULT 1,
    streak_days INT NOT NULL DEFAULT 1,
    base_points BIGINT NOT NULL DEFAULT 0,
    bonus_points BIGINT NOT NULL DEFAULT 0,
    total_points BIGINT NOT NULL DEFAULT 0,
    ledger_entry_id BIGINT UNSIGNED NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_mall_b2c_checkin_member_date (tenant_id, member_id, business_date),
    KEY idx_mall_b2c_checkin_member_time (tenant_id, member_id, business_date DESC, id DESC),
    CONSTRAINT chk_mall_b2c_checkin_record_vals CHECK (
        cycle_day >= 1
        AND streak_days >= 1
        AND base_points >= 0
        AND bonus_points >= 0
        AND total_points = base_points + bonus_points
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
