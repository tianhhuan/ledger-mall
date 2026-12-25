SET time_zone = '+00:00';

-- Group-buy order type on the consolidated pay order
ALTER TABLE mall_pay_order
    DROP CHECK chk_mall_pay_order_type,
    ADD CONSTRAINT chk_mall_pay_order_type CHECK (order_type IN ('NORMAL', 'SECKILL', 'GROUP_BUY'));

-- 1. Group-buy activities (platform-wide merchant_id=0 or merchant-scoped)
CREATE TABLE IF NOT EXISTS mall_group_buy_activity (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    merchant_id BIGINT UNSIGNED NOT NULL DEFAULT 0,
    title VARCHAR(128) NOT NULL,
    start_at DATETIME(3) NOT NULL,
    end_at DATETIME(3) NOT NULL,
    buyer_entry_enabled TINYINT(1) NOT NULL DEFAULT 0,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'DRAFT',
    version BIGINT UNSIGNED NOT NULL DEFAULT 1,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    KEY idx_mall_gb_act_status (tenant_id, status, start_at, end_at),
    KEY idx_mall_gb_act_merchant (tenant_id, merchant_id, id),
    CONSTRAINT chk_mall_gb_act_vals CHECK (
        end_at > start_at
        AND buyer_entry_enabled IN (0, 1)
        AND status IN ('DRAFT', 'ACTIVE', 'PAUSED', 'ENDED')
        AND version >= 1
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 2. Group-buy SKU configuration: group price, required member count, purchase limit, validity and stock
CREATE TABLE IF NOT EXISTS mall_group_buy_item (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    activity_id BIGINT UNSIGNED NOT NULL,
    merchant_id BIGINT UNSIGNED NOT NULL,
    spu_id BIGINT UNSIGNED NOT NULL,
    sku_id BIGINT UNSIGNED NOT NULL,
    group_price_cents BIGINT NOT NULL,
    group_size INT NOT NULL,
    total_stock INT NOT NULL,
    remaining_stock INT NOT NULL,
    purchase_limit INT NOT NULL,
    group_valid_minutes INT NOT NULL,
    sort_order INT NOT NULL DEFAULT 0,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'ACTIVE',
    version BIGINT UNSIGNED NOT NULL DEFAULT 1,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_mall_gb_item_sku (tenant_id, activity_id, sku_id),
    KEY idx_mall_gb_item_act (tenant_id, activity_id, status, sort_order, id),
    CONSTRAINT chk_mall_gb_item_vals CHECK (
        group_price_cents >= 0
        AND group_size >= 2
        AND total_stock > 0
        AND remaining_stock >= 0
        AND remaining_stock <= total_stock
        AND purchase_limit > 0
        AND group_valid_minutes > 0
        AND status IN ('ACTIVE', 'PAUSED')
        AND version >= 1
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 3. Group instances (same store + same activity item only)
CREATE TABLE IF NOT EXISTS mall_group_buy_group (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    group_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    activity_id BIGINT UNSIGNED NOT NULL,
    item_id BIGINT UNSIGNED NOT NULL,
    merchant_id BIGINT UNSIGNED NOT NULL,
    sku_id BIGINT UNSIGNED NOT NULL,
    leader_member_id BIGINT UNSIGNED NOT NULL,
    required_members INT NOT NULL,
    joined_members INT NOT NULL,
    paid_members INT NOT NULL DEFAULT 0,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'PENDING',
    expires_at DATETIME(3) NOT NULL,
    succeeded_at DATETIME(3) NULL,
    version BIGINT UNSIGNED NOT NULL DEFAULT 1,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_mall_gb_group_no (tenant_id, group_no),
    KEY idx_mall_gb_group_item (tenant_id, item_id, status, expires_at),
    KEY idx_mall_gb_group_leader (tenant_id, leader_member_id, id),
    CONSTRAINT chk_mall_gb_group_vals CHECK (
        required_members >= 2
        AND joined_members >= 0
        AND joined_members <= required_members
        AND paid_members >= 0
        AND paid_members <= joined_members
        AND status IN ('PENDING', 'SUCCESS', 'FAILED')
        AND expires_at > created_at
        AND version >= 1
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 4. Per-member group participation bound to one pay order (payment placeholder)
CREATE TABLE IF NOT EXISTS mall_group_buy_participant (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    group_id BIGINT UNSIGNED NOT NULL,
    group_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    activity_id BIGINT UNSIGNED NOT NULL,
    item_id BIGINT UNSIGNED NOT NULL,
    member_id BIGINT UNSIGNED NOT NULL,
    pay_order_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    quantity INT NOT NULL,
    unit_price_cents BIGINT NOT NULL,
    is_leader TINYINT(1) NOT NULL DEFAULT 0,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'RESERVED',
    paid_at DATETIME(3) NULL,
    released_at DATETIME(3) NULL,
    release_reason VARCHAR(64) NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_mall_gb_part_group_member (tenant_id, group_id, member_id),
    UNIQUE KEY uk_mall_gb_part_pay (tenant_id, pay_order_no),
    KEY idx_mall_gb_part_group (tenant_id, group_id, status, id),
    KEY idx_mall_gb_part_item_member (tenant_id, item_id, member_id, status),
    CONSTRAINT chk_mall_gb_part_vals CHECK (
        quantity > 0
        AND unit_price_cents >= 0
        AND is_leader IN (0, 1)
        AND status IN ('RESERVED', 'PAID', 'SUCCESS', 'RELEASED')
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
