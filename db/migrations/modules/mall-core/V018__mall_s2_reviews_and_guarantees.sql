SET time_zone = '+00:00';

CREATE TABLE IF NOT EXISTS mall_product_review (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    review_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    order_id BIGINT UNSIGNED NOT NULL,
    order_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    order_item_id BIGINT UNSIGNED NOT NULL,
    member_id BIGINT UNSIGNED NOT NULL,
    merchant_id BIGINT UNSIGNED NOT NULL,
    spu_id BIGINT UNSIGNED NOT NULL,
    sku_id BIGINT UNSIGNED NOT NULL,
    rating TINYINT UNSIGNED NOT NULL,
    content VARCHAR(1000) NOT NULL DEFAULT '',
    images_json JSON NULL,
    is_anonymous TINYINT(1) NOT NULL DEFAULT 0,
    is_auto TINYINT(1) NOT NULL DEFAULT 0,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'PUBLISHED',
    merchant_reply VARCHAR(1000) NULL,
    replied_by BIGINT UNSIGNED NULL,
    replied_at DATETIME(3) NULL,
    version BIGINT UNSIGNED NOT NULL DEFAULT 1,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_mall_review_no (tenant_id, review_no),
    UNIQUE KEY uk_mall_review_order_item (tenant_id, order_item_id),
    KEY idx_mall_review_spu (tenant_id, spu_id, status, created_at DESC, id DESC),
    KEY idx_mall_review_member (tenant_id, member_id, created_at DESC, id DESC),
    KEY idx_mall_review_merchant (tenant_id, merchant_id, status, created_at DESC, id DESC),
    KEY idx_mall_review_order (tenant_id, order_no, id),
    CONSTRAINT chk_mall_review_rating CHECK (rating BETWEEN 1 AND 5),
    CONSTRAINT chk_mall_review_flags CHECK (is_anonymous IN (0, 1) AND is_auto IN (0, 1)),
    CONSTRAINT chk_mall_review_status CHECK (status IN ('PUBLISHED', 'HIDDEN') AND version >= 1)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS mall_guarantee_service (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    service_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    name VARCHAR(100) NOT NULL,
    description VARCHAR(500) NULL,
    icon VARCHAR(128) NULL,
    sort_order INT NOT NULL DEFAULT 0,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'ACTIVE',
    version BIGINT UNSIGNED NOT NULL DEFAULT 1,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_mall_guarantee_code (tenant_id, service_code),
    KEY idx_mall_guarantee_status (tenant_id, status, sort_order, id),
    CONSTRAINT chk_mall_guarantee_status CHECK (status IN ('ACTIVE', 'DISABLED') AND version >= 1)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS mall_spu_guarantee (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    spu_id BIGINT UNSIGNED NOT NULL,
    guarantee_id BIGINT UNSIGNED NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_mall_spu_guarantee (tenant_id, spu_id, guarantee_id),
    KEY idx_mall_spu_guarantee_gid (tenant_id, guarantee_id, spu_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

INSERT IGNORE INTO mall_guarantee_service (tenant_id, service_code, name, description, icon, sort_order, status)
VALUES
    ('default', '7D_NO_REASON', '7天无理由退换', '签收后7天内商品完好支持无理由退换货', 'shield-check', 10, 'ACTIVE'),
    ('default', 'GENUINE_GUARANTEE', '正品保障', '平台严格把控货源与资质，假一赔十', 'badge-check', 20, 'ACTIVE'),
    ('default', 'FAST_SHIPPING', '极速发货', '订单支付后48小时内快速揽收发出', 'truck', 30, 'ACTIVE');

ALTER TABLE mall_pay_order
    ADD INDEX idx_mall_pay_order_status_paid (tenant_id, status, paid_at);

ALTER TABLE mall_order
    ADD INDEX idx_mall_order_status_paid (tenant_id, status, paid_at),
    ADD INDEX idx_mall_order_merchant_paid (tenant_id, merchant_id, status, paid_at);

ALTER TABLE mall_after_sale
    ADD INDEX idx_mall_as_status_refunded (tenant_id, status, refunded_at),
    ADD INDEX idx_mall_as_merchant_refunded (tenant_id, merchant_id, status, refunded_at);
