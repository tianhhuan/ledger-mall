SET time_zone = '+00:00';

-- 1. Multi-coupon stacking, points deduction, seckill flag on mall_pay_order & coupon refund index
ALTER TABLE mall_pay_order
    ADD COLUMN order_type VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'NORMAL' AFTER member_id,
    ADD COLUMN seckill_activity_id BIGINT UNSIGNED NULL AFTER order_type,
    ADD COLUMN coupon_nos_json JSON NULL AFTER coupon_no,
    ADD COLUMN points_used BIGINT NOT NULL DEFAULT 0 AFTER coupon_nos_json,
    ADD COLUMN points_discount_cents BIGINT NOT NULL DEFAULT 0 AFTER points_used,
    ADD CONSTRAINT chk_mall_pay_order_type CHECK (order_type IN ('NORMAL', 'SECKILL')),
    ADD CONSTRAINT chk_mall_pay_order_points CHECK (points_used >= 0 AND points_discount_cents >= 0);

ALTER TABLE mall_user_coupon
    ADD INDEX idx_mall_user_coupon_used (tenant_id, used_pay_order_no);

-- 2. Seckill marketing tables
CREATE TABLE IF NOT EXISTS mall_seckill_activity (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    merchant_id BIGINT UNSIGNED NOT NULL DEFAULT 0,
    title VARCHAR(128) NOT NULL,
    start_at DATETIME(3) NOT NULL,
    end_at DATETIME(3) NOT NULL,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'DRAFT',
    version BIGINT UNSIGNED NOT NULL DEFAULT 1,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    KEY idx_mall_seckill_act_status (tenant_id, status, start_at, end_at),
    KEY idx_mall_seckill_act_merchant (tenant_id, merchant_id, id),
    CONSTRAINT chk_mall_seckill_act_vals CHECK (
        end_at > start_at
        AND status IN ('DRAFT', 'ACTIVE', 'PAUSED', 'ENDED')
        AND version >= 1
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS mall_seckill_item (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    activity_id BIGINT UNSIGNED NOT NULL,
    merchant_id BIGINT UNSIGNED NOT NULL,
    spu_id BIGINT UNSIGNED NOT NULL,
    sku_id BIGINT UNSIGNED NOT NULL,
    seckill_price_cents BIGINT NOT NULL,
    total_stock INT NOT NULL,
    remaining_stock INT NOT NULL,
    once_limit INT NOT NULL DEFAULT 1,
    user_total_limit INT NOT NULL DEFAULT 1,
    sort_order INT NOT NULL DEFAULT 0,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'ACTIVE',
    version BIGINT UNSIGNED NOT NULL DEFAULT 1,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_mall_seckill_item_sku (tenant_id, activity_id, sku_id),
    KEY idx_mall_seckill_item_act (tenant_id, activity_id, status, sort_order, id),
    CONSTRAINT chk_mall_seckill_item_vals CHECK (
        seckill_price_cents >= 0
        AND total_stock > 0
        AND remaining_stock >= 0
        AND remaining_stock <= total_stock
        AND once_limit > 0
        AND user_total_limit >= once_limit
        AND status IN ('ACTIVE', 'PAUSED')
        AND version >= 1
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS mall_seckill_order (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    pay_order_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    activity_id BIGINT UNSIGNED NOT NULL,
    seckill_item_id BIGINT UNSIGNED NOT NULL,
    member_id BIGINT UNSIGNED NOT NULL,
    sku_id BIGINT UNSIGNED NOT NULL,
    quantity INT NOT NULL,
    seckill_price_cents BIGINT NOT NULL,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'RESERVED',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_mall_seckill_order_pay (tenant_id, pay_order_no, seckill_item_id),
    KEY idx_mall_seckill_order_user (tenant_id, activity_id, sku_id, member_id, status),
    CONSTRAINT chk_mall_seckill_order_vals CHECK (
        quantity > 0
        AND seckill_price_cents >= 0
        AND status IN ('RESERVED', 'CONFIRMED', 'RELEASED')
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 3. Two-level distribution tables
CREATE TABLE IF NOT EXISTS mall_distribution_config (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    enabled TINYINT(1) NOT NULL DEFAULT 1,
    level1_bps INT NOT NULL DEFAULT 500,
    level2_bps INT NOT NULL DEFAULT 200,
    freeze_days INT NOT NULL DEFAULT 7,
    updated_by BIGINT UNSIGNED NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_mall_dist_cfg_tenant (tenant_id),
    CONSTRAINT chk_mall_dist_cfg_vals CHECK (
        enabled IN (0, 1)
        AND level1_bps BETWEEN 0 AND 5000
        AND level2_bps BETWEEN 0 AND 5000
        AND level1_bps + level2_bps <= 8000
        AND freeze_days BETWEEN 0 AND 365
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

INSERT IGNORE INTO mall_distribution_config (tenant_id, enabled, level1_bps, level2_bps, freeze_days)
VALUES ('default', 1, 500, 200, 7);

CREATE TABLE IF NOT EXISTS mall_distribution_product (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    spu_id BIGINT UNSIGNED NOT NULL,
    enabled TINYINT(1) NOT NULL DEFAULT 1,
    level1_bps INT NULL,
    level2_bps INT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_mall_dist_prod_spu (tenant_id, spu_id),
    CONSTRAINT chk_mall_dist_prod_vals CHECK (
        enabled IN (0, 1)
        AND (level1_bps IS NULL OR level1_bps BETWEEN 0 AND 5000)
        AND (level2_bps IS NULL OR level2_bps BETWEEN 0 AND 5000)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS mall_distributor (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    member_id BIGINT UNSIGNED NOT NULL,
    parent_member_id BIGINT UNSIGNED NULL,
    grandparent_member_id BIGINT UNSIGNED NULL,
    invite_code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'ACTIVE',
    total_commission_cents BIGINT NOT NULL DEFAULT 0,
    frozen_commission_cents BIGINT NOT NULL DEFAULT 0,
    available_commission_cents BIGINT NOT NULL DEFAULT 0,
    version BIGINT UNSIGNED NOT NULL DEFAULT 1,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_mall_distributor_member (tenant_id, member_id),
    UNIQUE KEY uk_mall_distributor_invite (tenant_id, invite_code),
    KEY idx_mall_distributor_parent (tenant_id, parent_member_id),
    CONSTRAINT chk_mall_distributor_vals CHECK (
        status IN ('ACTIVE', 'FROZEN')
        AND total_commission_cents >= 0
        AND frozen_commission_cents >= 0
        AND available_commission_cents >= 0
        AND version >= 1
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS mall_distribution_order (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    order_id BIGINT UNSIGNED NOT NULL,
    order_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    pay_order_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    buyer_member_id BIGINT UNSIGNED NOT NULL,
    beneficiary_member_id BIGINT UNSIGNED NOT NULL,
    level TINYINT UNSIGNED NOT NULL,
    commission_base_cents BIGINT NOT NULL,
    commission_bps INT NOT NULL,
    commission_cents BIGINT NOT NULL,
    ledger_hold_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'FROZEN',
    freeze_until DATETIME(3) NOT NULL,
    settled_at DATETIME(3) NULL,
    released_at DATETIME(3) NULL,
    release_reason VARCHAR(255) NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_mall_dist_order_level (tenant_id, order_no, level),
    KEY idx_mall_dist_order_beneficiary (tenant_id, beneficiary_member_id, status, id),
    KEY idx_mall_dist_order_status (tenant_id, status, freeze_until, id),
    CONSTRAINT chk_mall_dist_order_vals CHECK (
        level IN (1, 2)
        AND commission_base_cents >= 0
        AND commission_bps BETWEEN 0 AND 10000
        AND commission_cents > 0
        AND status IN ('FROZEN', 'SETTLED', 'RELEASED')
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 4. Light Operations Slots & Platform Agreements
CREATE TABLE IF NOT EXISTS mall_ops_slot (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    slot_type VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    title VARCHAR(128) NOT NULL,
    subtitle VARCHAR(255) NULL,
    image_url VARCHAR(512) NULL,
    link_url VARCHAR(512) NULL,
    spu_id BIGINT UNSIGNED NULL,
    sort_order INT NOT NULL DEFAULT 0,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'ACTIVE',
    start_at DATETIME(3) NULL,
    end_at DATETIME(3) NULL,
    version BIGINT UNSIGNED NOT NULL DEFAULT 1,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    KEY idx_mall_ops_slot_type (tenant_id, slot_type, status, sort_order, id),
    CONSTRAINT chk_mall_ops_slot_vals CHECK (
        slot_type IN ('BANNER', 'KINGKONG', 'FEATURED')
        AND status IN ('ACTIVE', 'DISABLED')
        AND version >= 1
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS mall_platform_agreement (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    agreement_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    title VARCHAR(128) NOT NULL,
    content MEDIUMTEXT NOT NULL,
    version_no VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT '1.0',
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'PUBLISHED',
    published_at DATETIME(3) NULL,
    updated_by BIGINT UNSIGNED NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_mall_agreement_code (tenant_id, agreement_code),
    KEY idx_mall_agreement_status (tenant_id, status, id),
    CONSTRAINT chk_mall_agreement_status CHECK (status IN ('PUBLISHED', 'DRAFT'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

INSERT IGNORE INTO mall_platform_agreement
    (tenant_id, agreement_code, title, content, version_no, status, published_at)
VALUES
    ('default', 'USER_TERMS', '用户服务协议',
     '欢迎使用 LedgerMall 平台服务。注册与下单即表示您同意遵守平台交易规则、实名账户安全规范与售后保障条款。',
     '1.0', 'PUBLISHED', UTC_TIMESTAMP(3)),
    ('default', 'PRIVACY_POLICY', '隐私保护政策',
     'LedgerMall 严格遵循最小必要原则收集与使用您的账号、收货地址及订单履约信息，并采取加密存储与权限隔离保护您的隐私安全。',
     '1.0', 'PUBLISHED', UTC_TIMESTAMP(3));
