SET time_zone = '+00:00';

-- 1. Storefront browse/checkout funnel events (real client beacons, never derived from orders)
CREATE TABLE IF NOT EXISTS mall_analytics_event (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    event_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    event_type VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    member_id BIGINT UNSIGNED NOT NULL DEFAULT 0,
    visitor_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    merchant_id BIGINT UNSIGNED NOT NULL DEFAULT 0,
    spu_id BIGINT UNSIGNED NOT NULL DEFAULT 0,
    sku_id BIGINT UNSIGNED NOT NULL DEFAULT 0,
    occurred_at DATETIME(3) NOT NULL,
    received_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_mall_ae_event (tenant_id, event_id),
    KEY idx_mall_ae_type_date (tenant_id, event_type, occurred_at, merchant_id),
    KEY idx_mall_ae_merchant_date (tenant_id, merchant_id, event_type, occurred_at),
    KEY idx_mall_ae_spu_date (tenant_id, spu_id, event_type, occurred_at),
    CONSTRAINT chk_mall_ae_type CHECK (event_type IN ('PRODUCT_VIEW', 'ADD_TO_CART', 'CHECKOUT_START', 'ORDER_PAID')),
    CONSTRAINT chk_mall_ae_visitor CHECK (CHAR_LENGTH(visitor_id) > 0 AND CHAR_LENGTH(visitor_id) <= 64)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 2. Daily tenant/merchant/business-date aggregates (merchant_id=0 is the platform consolidated row)
CREATE TABLE IF NOT EXISTS mall_analytics_daily (
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    merchant_id BIGINT UNSIGNED NOT NULL DEFAULT 0,
    stat_date DATE NOT NULL,
    paid_gmv_cents BIGINT NOT NULL DEFAULT 0,
    paid_order_count BIGINT NOT NULL DEFAULT 0,
    item_payable_cents BIGINT NOT NULL DEFAULT 0,
    paid_member_count BIGINT NOT NULL DEFAULT 0,
    repeat_member_count BIGINT NOT NULL DEFAULT 0,
    refund_total_cents BIGINT NOT NULL DEFAULT 0,
    refund_count BIGINT NOT NULL DEFAULT 0,
    net_turnover_cents BIGINT NOT NULL DEFAULT 0,
    coupon_issued_count BIGINT NOT NULL DEFAULT 0,
    coupon_used_count BIGINT NOT NULL DEFAULT 0,
    group_created_count BIGINT NOT NULL DEFAULT 0,
    group_succeeded_count BIGINT NOT NULL DEFAULT 0,
    group_failed_count BIGINT NOT NULL DEFAULT 0,
    product_view_visitors BIGINT NOT NULL DEFAULT 0,
    add_to_cart_visitors BIGINT NOT NULL DEFAULT 0,
    checkout_visitors BIGINT NOT NULL DEFAULT 0,
    paid_visitors BIGINT NOT NULL DEFAULT 0,
    computed_at DATETIME(3) NOT NULL,
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (tenant_id, merchant_id, stat_date),
    KEY idx_mall_ad_tenant_date (tenant_id, stat_date, merchant_id),
    CONSTRAINT chk_mall_ad_non_negative CHECK (
        paid_gmv_cents >= 0
        AND paid_order_count >= 0
        AND item_payable_cents >= 0
        AND paid_member_count >= 0
        AND repeat_member_count >= 0
        AND refund_total_cents >= 0
        AND refund_count >= 0
        AND coupon_issued_count >= 0
        AND coupon_used_count >= 0
        AND group_created_count >= 0
        AND group_succeeded_count >= 0
        AND group_failed_count >= 0
        AND product_view_visitors >= 0
        AND add_to_cart_visitors >= 0
        AND checkout_visitors >= 0
        AND paid_visitors >= 0
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

SET @mall_admin_id = (SELECT id FROM sys_user WHERE username = 'admin');
SET @mall_center_id = (SELECT id FROM sys_menu WHERE route_name = 'MallCenter');

INSERT INTO sys_menu (parent_id, type, title, permission, visible, sort, module_key, created_by, updated_by)
VALUES
    (@mall_center_id, 'BUTTON', '重算商城经营分析日报', 'mall:analytics:write', 0, 342, 'mall', @mall_admin_id, @mall_admin_id)
ON DUPLICATE KEY UPDATE id = sys_menu.id;

INSERT INTO sys_role_menu (role_id, menu_id)
SELECT role.id, menu.id
FROM sys_role AS role
JOIN sys_menu AS menu ON menu.parent_id = @mall_center_id
WHERE role.code = 'SUPER_ADMIN'
ON DUPLICATE KEY UPDATE menu_id = sys_role_menu.menu_id;
