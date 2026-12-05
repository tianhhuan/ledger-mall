SET time_zone = '+00:00';

CREATE TABLE IF NOT EXISTS mall_b2c_member_tier (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tier_code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    tier_name VARCHAR(64) NOT NULL,
    min_growth_value BIGINT NOT NULL DEFAULT 0,
    points_rate_bps INT NOT NULL DEFAULT 10000,
    sort_order INT NOT NULL,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'ACTIVE',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_b2c_tier_code (tier_code),
    KEY idx_b2c_tier_growth (status, min_growth_value, sort_order),
    CONSTRAINT chk_b2c_tier_growth CHECK (min_growth_value >= 0),
    CONSTRAINT chk_b2c_tier_rate CHECK (points_rate_bps >= 0 AND points_rate_bps <= 100000),
    CONSTRAINT chk_b2c_tier_status CHECK (status IN ('ACTIVE', 'DISABLED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

INSERT IGNORE INTO mall_b2c_member_tier (tier_code, tier_name, min_growth_value, points_rate_bps, sort_order, status)
VALUES
    ('BRONZE', '青铜会员', 0, 10000, 1, 'ACTIVE'),
    ('SILVER', '白银会员', 10000, 12000, 2, 'ACTIVE'),
    ('GOLD', '黄金会员', 50000, 15000, 3, 'ACTIVE'),
    ('PLATINUM', '铂金会员', 200000, 20000, 4, 'ACTIVE');

CREATE TABLE IF NOT EXISTS mall_b2c_member_account (
    member_id BIGINT UNSIGNED NOT NULL,
    tier_code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'BRONZE',
    growth_value BIGINT NOT NULL DEFAULT 0,
    points_balance BIGINT NOT NULL DEFAULT 0,
    lifetime_points_earned BIGINT NOT NULL DEFAULT 0,
    lifetime_points_spent BIGINT NOT NULL DEFAULT 0,
    version BIGINT UNSIGNED NOT NULL DEFAULT 0,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (member_id),
    CONSTRAINT chk_b2c_acc_vals CHECK (
        growth_value >= 0
        AND points_balance >= 0
        AND lifetime_points_earned >= 0
        AND lifetime_points_spent >= 0
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS mall_b2c_points_ledger (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    member_id BIGINT UNSIGNED NOT NULL,
    change_type VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    delta_points BIGINT NOT NULL,
    balance_after BIGINT NOT NULL,
    growth_delta BIGINT NOT NULL DEFAULT 0,
    ref_type VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ref_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    idempotency_key VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    remark VARCHAR(255) NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_b2c_points_idem (idempotency_key),
    KEY idx_b2c_points_member_time (member_id, created_at DESC, id DESC),
    CONSTRAINT chk_b2c_points_type CHECK (
        change_type IN ('ORDER_EARN', 'AFTERSALE_CLAWBACK', 'COUPON_REDEEM', 'ADMIN_ADJUST')
        AND balance_after >= 0
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
