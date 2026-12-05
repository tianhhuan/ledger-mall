SET time_zone = '+00:00';

ALTER TABLE mall_order
    ADD COLUMN shipping_refunded_cents BIGINT NOT NULL DEFAULT 0 AFTER refunded_amount_cents,
    ADD COLUMN settled_platform_promo_cents BIGINT NOT NULL DEFAULT 0 AFTER shipping_refunded_cents,
    ADD COLUMN settled_commission_cents BIGINT NOT NULL DEFAULT 0 AFTER settled_platform_promo_cents,
    ADD COLUMN refunded_platform_promo_cents BIGINT NOT NULL DEFAULT 0 AFTER settled_commission_cents,
    ADD COLUMN refunded_commission_cents BIGINT NOT NULL DEFAULT 0 AFTER refunded_platform_promo_cents,
    DROP CHECK ck_mall_order_status,
    ADD CONSTRAINT ck_mall_order_status CHECK (
        status IN ('PENDING_PAYMENT', 'PAID', 'PARTIALLY_SHIPPED', 'SHIPPED', 'COMPLETED', 'CLOSED')
    ),
    ADD CONSTRAINT chk_mall_order_refund_ext CHECK (
        shipping_refunded_cents >= 0
        AND shipping_refunded_cents <= shipping_amount_cents
        AND settled_platform_promo_cents >= 0
        AND settled_platform_promo_cents <= platform_discount_cents
        AND settled_commission_cents >= 0
        AND refunded_platform_promo_cents >= 0
        AND refunded_platform_promo_cents <= platform_discount_cents
        AND refunded_commission_cents >= 0
        AND refunded_commission_cents <= settled_commission_cents
    );

ALTER TABLE mall_order_item
    ADD COLUMN shipped_qty INT NOT NULL DEFAULT 0 AFTER payable_amount_cents,
    ADD COLUMN refunded_platform_discount_cents BIGINT NOT NULL DEFAULT 0 AFTER refunded_amount_cents,
    ADD COLUMN refunded_merchant_discount_cents BIGINT NOT NULL DEFAULT 0 AFTER refunded_platform_discount_cents,
    ADD CONSTRAINT chk_mall_order_item_fulfill CHECK (
        shipped_qty >= 0
        AND shipped_qty <= quantity
        AND refunded_platform_discount_cents >= 0
        AND refunded_platform_discount_cents <= platform_discount_cents
        AND refunded_merchant_discount_cents >= 0
        AND refunded_merchant_discount_cents <= merchant_discount_cents
    );

ALTER TABLE mall_inventory_log
    DROP CHECK ck_mall_inv_log_type,
    ADD CONSTRAINT ck_mall_inv_log_type CHECK (
        change_type IN ('INIT', 'ADJUST', 'RESERVE', 'CONFIRM', 'RELEASE', 'REFUND_RESTOCK')
    );

CREATE TABLE IF NOT EXISTS mall_shipping_template (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    merchant_id BIGINT UNSIGNED NOT NULL,
    template_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    name VARCHAR(128) NOT NULL,
    charge_type VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    free_threshold_cents BIGINT NOT NULL DEFAULT 0,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'ACTIVE',
    version BIGINT UNSIGNED NOT NULL DEFAULT 1,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_mall_ship_tpl_code (tenant_id, merchant_id, template_code),
    KEY idx_mall_ship_tpl_merchant (tenant_id, merchant_id, status, id),
    CONSTRAINT chk_mall_ship_tpl_vals CHECK (
        charge_type IN ('FREE', 'FLAT', 'BY_QTY', 'BY_WEIGHT')
        AND free_threshold_cents >= 0
        AND status IN ('ACTIVE', 'DISABLED')
        AND version >= 1
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS mall_shipping_template_rule (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    template_id BIGINT UNSIGNED NOT NULL,
    region_code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    first_unit BIGINT NOT NULL DEFAULT 1,
    first_fee_cents BIGINT NOT NULL DEFAULT 0,
    extra_unit BIGINT NOT NULL DEFAULT 1,
    extra_fee_cents BIGINT NOT NULL DEFAULT 0,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_mall_ship_rule_region (tenant_id, template_id, region_code),
    CONSTRAINT chk_mall_ship_rule_vals CHECK (
        first_unit >= 1
        AND first_fee_cents >= 0
        AND extra_unit >= 1
        AND extra_fee_cents >= 0
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS mall_shipment (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    shipment_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    order_id BIGINT UNSIGNED NOT NULL,
    order_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    merchant_id BIGINT UNSIGNED NOT NULL,
    carrier_code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    carrier_name VARCHAR(64) NOT NULL,
    tracking_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'SHIPPED',
    remark VARCHAR(255) NULL,
    shipped_by BIGINT UNSIGNED NULL,
    shipped_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_mall_shipment_no (tenant_id, shipment_no),
    KEY idx_mall_shipment_order (tenant_id, order_no, id),
    KEY idx_mall_shipment_merchant (tenant_id, merchant_id, id),
    CONSTRAINT chk_mall_shipment_status CHECK (status IN ('SHIPPED', 'DELIVERED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS mall_shipment_item (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    shipment_id BIGINT UNSIGNED NOT NULL,
    shipment_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    order_id BIGINT UNSIGNED NOT NULL,
    order_item_id BIGINT UNSIGNED NOT NULL,
    sku_id BIGINT UNSIGNED NOT NULL,
    quantity INT NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_mall_ship_item (tenant_id, shipment_id, order_item_id),
    KEY idx_mall_ship_item_order_item (tenant_id, order_item_id),
    CONSTRAINT chk_mall_ship_item_qty CHECK (quantity > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS mall_after_sale (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    after_sale_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    idempotency_key VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    refund_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    order_id BIGINT UNSIGNED NOT NULL,
    order_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    pay_order_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    member_id BIGINT UNSIGNED NOT NULL,
    merchant_id BIGINT UNSIGNED NOT NULL,
    after_sale_type VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    status VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    reason_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    description VARCHAR(500) NULL,
    order_settled_snapshot TINYINT(1) NOT NULL DEFAULT 0,
    refund_goods_cents BIGINT NOT NULL DEFAULT 0,
    refund_shipping_cents BIGINT NOT NULL DEFAULT 0,
    refund_buyer_cents BIGINT NOT NULL DEFAULT 0,
    refund_platform_promo_cents BIGINT NOT NULL DEFAULT 0,
    refund_merchant_promo_cents BIGINT NOT NULL DEFAULT 0,
    refund_commission_cents BIGINT NOT NULL DEFAULT 0,
    restock_on_refund TINYINT(1) NOT NULL DEFAULT 1,
    return_carrier_code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NULL,
    return_tracking_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    return_shipped_at DATETIME(3) NULL,
    merchant_reviewed_by BIGINT UNSIGNED NULL,
    merchant_reviewed_at DATETIME(3) NULL,
    merchant_review_remark VARCHAR(500) NULL,
    merchant_deadline_at DATETIME(3) NULL,
    arbitrated_by BIGINT UNSIGNED NULL,
    arbitrated_at DATETIME(3) NULL,
    arbitration_remark VARCHAR(500) NULL,
    gateway_refund_no VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL,
    refund_ledger_tx_id BIGINT NULL,
    refunded_at DATETIME(3) NULL,
    version BIGINT UNSIGNED NOT NULL DEFAULT 1,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_mall_after_sale_no (tenant_id, after_sale_no),
    UNIQUE KEY uk_mall_after_sale_idem (tenant_id, member_id, idempotency_key),
    UNIQUE KEY uk_mall_after_sale_refund_no (tenant_id, refund_no),
    KEY idx_mall_as_order (tenant_id, order_no, id),
    KEY idx_mall_as_member (tenant_id, member_id, status, id),
    KEY idx_mall_as_merchant (tenant_id, merchant_id, status, id),
    CONSTRAINT chk_mall_after_sale_type CHECK (after_sale_type IN ('REFUND_ONLY', 'RETURN_REFUND')),
    CONSTRAINT chk_mall_after_sale_status CHECK (
        status IN (
            'MERCHANT_REVIEWING', 'MERCHANT_REJECTED', 'PLATFORM_REVIEWING', 'PLATFORM_ARBITRATING',
            'WAIT_BUYER_RETURN', 'BUYER_RETURNED', 'REFUNDING', 'REFUNDED', 'CLOSED_REJECTED', 'CANCELLED'
        )
    ),
    CONSTRAINT chk_mall_after_sale_amt CHECK (
        refund_goods_cents >= 0
        AND refund_shipping_cents >= 0
        AND refund_buyer_cents >= 0
        AND refund_platform_promo_cents >= 0
        AND refund_merchant_promo_cents >= 0
        AND refund_commission_cents >= 0
        AND refund_buyer_cents = refund_goods_cents + refund_shipping_cents
    ),
    CONSTRAINT ck_mall_after_sale_version CHECK (version >= 1)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS mall_after_sale_item (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    after_sale_id BIGINT UNSIGNED NOT NULL,
    after_sale_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    order_id BIGINT UNSIGNED NOT NULL,
    order_item_id BIGINT UNSIGNED NOT NULL,
    sku_id BIGINT UNSIGNED NOT NULL,
    quantity INT NOT NULL,
    refund_buyer_cents BIGINT NOT NULL,
    refund_platform_promo_cents BIGINT NOT NULL DEFAULT 0,
    refund_merchant_promo_cents BIGINT NOT NULL DEFAULT 0,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_mall_as_item (tenant_id, after_sale_id, order_item_id),
    KEY idx_mall_as_item_order_item (tenant_id, order_item_id),
    CONSTRAINT chk_mall_as_item_vals CHECK (
        quantity > 0
        AND refund_buyer_cents >= 0
        AND refund_platform_promo_cents >= 0
        AND refund_merchant_promo_cents >= 0
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS mall_after_sale_log (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    after_sale_id BIGINT UNSIGNED NOT NULL,
    after_sale_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    from_status VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NULL,
    to_status VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    action VARCHAR(48) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    actor_type VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    actor_id BIGINT UNSIGNED NULL,
    remark VARCHAR(500) NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    KEY idx_mall_as_log_as (tenant_id, after_sale_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
