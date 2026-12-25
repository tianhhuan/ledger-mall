SET time_zone = '+00:00';

-- 1. Platform pickup switch (default disabled until verification capability is delivered)
CREATE TABLE IF NOT EXISTS mall_pickup_config (
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    pickup_enabled TINYINT(1) NOT NULL DEFAULT 0,
    version BIGINT UNSIGNED NOT NULL DEFAULT 1,
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (tenant_id),
    CONSTRAINT chk_mall_pickup_cfg CHECK (pickup_enabled IN (0, 1) AND version >= 1)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

INSERT INTO mall_pickup_config (tenant_id, pickup_enabled, version)
VALUES ('default', 0, 1)
ON DUPLICATE KEY UPDATE tenant_id = mall_pickup_config.tenant_id;

-- 2. Pickup stores maintained by platform admins and merchants
CREATE TABLE IF NOT EXISTS mall_pickup_store (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    merchant_id BIGINT UNSIGNED NOT NULL DEFAULT 0,
    store_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    name VARCHAR(128) NOT NULL,
    contact_name VARCHAR(100) NOT NULL,
    contact_mobile VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    province_name VARCHAR(100) NOT NULL,
    city_name VARCHAR(100) NOT NULL,
    district_name VARCHAR(100) NOT NULL,
    detail_address VARCHAR(255) NOT NULL,
    region_code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'DEFAULT',
    business_hours_json JSON NOT NULL,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'ACTIVE',
    version BIGINT UNSIGNED NOT NULL DEFAULT 1,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_mall_pickup_store_no (tenant_id, store_no),
    KEY idx_mall_pickup_store_merchant (tenant_id, merchant_id, status, id),
    CONSTRAINT chk_mall_pickup_store_vals CHECK (
        status IN ('ACTIVE', 'DISABLED')
        AND version >= 1
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 3. Pickup-eligible SPUs per store
CREATE TABLE IF NOT EXISTS mall_pickup_store_product (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    store_id BIGINT UNSIGNED NOT NULL,
    spu_id BIGINT UNSIGNED NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_mall_pickup_product (tenant_id, store_id, spu_id),
    KEY idx_mall_pickup_product_spu (tenant_id, spu_id, store_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 4. Store verification staff directory
CREATE TABLE IF NOT EXISTS mall_pickup_staff (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    merchant_id BIGINT UNSIGNED NOT NULL DEFAULT 0,
    store_id BIGINT UNSIGNED NOT NULL,
    staff_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    name VARCHAR(100) NOT NULL,
    mobile VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    role_code VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'VERIFIER',
    operator_id BIGINT UNSIGNED NULL,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'ACTIVE',
    version BIGINT UNSIGNED NOT NULL DEFAULT 1,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_mall_pickup_staff_no (tenant_id, staff_no),
    KEY idx_mall_pickup_staff_store (tenant_id, store_id, status, id),
    KEY idx_mall_pickup_staff_merchant (tenant_id, merchant_id, status, id),
    CONSTRAINT chk_mall_pickup_staff_vals CHECK (
        role_code IN ('VERIFIER', 'MANAGER')
        AND status IN ('ACTIVE', 'DISABLED')
        AND version >= 1
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 5. Order fulfillment snapshot (delivery is the default for all existing rows)
ALTER TABLE mall_order
    ADD COLUMN fulfillment_type VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'DELIVERY' AFTER merchant_id,
    ADD COLUMN pickup_store_id BIGINT UNSIGNED NULL AFTER fulfillment_type,
    ADD COLUMN pickup_store_merchant_id BIGINT UNSIGNED NOT NULL DEFAULT 0 AFTER pickup_store_id,
    ADD COLUMN pickup_store_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL AFTER pickup_store_merchant_id,
    ADD COLUMN pickup_store_name VARCHAR(128) NULL AFTER pickup_store_no,
    ADD COLUMN pickup_store_address VARCHAR(512) NULL AFTER pickup_store_name,
    ADD COLUMN pickup_store_contact_name VARCHAR(100) NULL AFTER pickup_store_address,
    ADD COLUMN pickup_store_contact_mobile VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NULL AFTER pickup_store_contact_name,
    ADD COLUMN pickup_store_region_code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NULL AFTER pickup_store_contact_mobile,
    ADD COLUMN pickup_store_business_hours_json JSON NULL AFTER pickup_store_region_code,
    DROP CHECK ck_mall_order_status,
    ADD CONSTRAINT ck_mall_order_status CHECK (
        status IN ('PENDING_PAYMENT', 'PAID', 'PARTIALLY_SHIPPED', 'SHIPPED',
                   'PICKUP_PENDING_VERIFY', 'COMPLETED', 'CLOSED')
    ),
    ADD CONSTRAINT chk_mall_order_fulfillment CHECK (
        fulfillment_type IN ('DELIVERY', 'PICKUP')
        AND (
            (fulfillment_type = 'DELIVERY' AND pickup_store_id IS NULL)
            OR (
                fulfillment_type = 'PICKUP'
                AND pickup_store_id IS NOT NULL AND pickup_store_id > 0
                AND pickup_store_merchant_id >= 0
                AND pickup_store_no IS NOT NULL AND pickup_store_name IS NOT NULL
                AND pickup_store_address IS NOT NULL AND pickup_store_contact_name IS NOT NULL
                AND pickup_store_contact_mobile IS NOT NULL
                AND pickup_store_business_hours_json IS NOT NULL
            )
        )
    ),
    ADD KEY idx_mall_order_pickup (tenant_id, fulfillment_type, pickup_store_id, status, id);

SET @mall_admin_id = (SELECT id FROM sys_user WHERE username = 'admin');
SET @mall_center_id = (SELECT id FROM sys_menu WHERE route_name = 'MallCenter');

INSERT INTO sys_menu (parent_id, type, title, permission, visible, sort, module_key, created_by, updated_by)
VALUES
    (@mall_center_id, 'BUTTON', '读取门店自提配置', 'mall:pickup:read', 0, 369, 'mall', @mall_admin_id, @mall_admin_id),
    (@mall_center_id, 'BUTTON', '管理门店自提配置', 'mall:pickup:write', 0, 370, 'mall', @mall_admin_id, @mall_admin_id)
ON DUPLICATE KEY UPDATE id = sys_menu.id;

INSERT INTO sys_role_menu (role_id, menu_id)
SELECT role.id, menu.id
FROM sys_role AS role
JOIN sys_menu AS menu ON menu.parent_id = @mall_center_id
WHERE role.code = 'SUPER_ADMIN'
ON DUPLICATE KEY UPDATE menu_id = sys_role_menu.menu_id;
