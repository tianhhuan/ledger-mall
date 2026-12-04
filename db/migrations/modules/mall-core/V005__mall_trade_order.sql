SET time_zone = '+00:00';

CREATE TABLE IF NOT EXISTS mall_cart_item (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    member_id BIGINT UNSIGNED NOT NULL,
    merchant_id BIGINT UNSIGNED NOT NULL,
    spu_id BIGINT UNSIGNED NOT NULL,
    sku_id BIGINT UNSIGNED NOT NULL,
    quantity INT NOT NULL,
    selected TINYINT(1) NOT NULL DEFAULT 1,
    version BIGINT UNSIGNED NOT NULL DEFAULT 1,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_mall_cart_member_sku (tenant_id, member_id, sku_id),
    KEY idx_mall_cart_member (tenant_id, member_id, id),
    CONSTRAINT chk_mall_cart_qty CHECK (quantity > 0),
    CONSTRAINT ck_mall_cart_version CHECK (version >= 1)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS mall_coupon_template (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    merchant_id BIGINT UNSIGNED NOT NULL DEFAULT 0,
    template_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    name VARCHAR(128) NOT NULL,
    discount_type VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    funding_party VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    platform_share_bps INT NOT NULL,
    threshold_cents BIGINT NOT NULL DEFAULT 0,
    discount_value BIGINT NOT NULL,
    max_discount_cents BIGINT NOT NULL DEFAULT 0,
    total_quota INT NOT NULL,
    issued_qty INT NOT NULL DEFAULT 0,
    per_member_limit INT NOT NULL DEFAULT 1,
    valid_from DATETIME(3) NOT NULL,
    valid_to DATETIME(3) NOT NULL,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'ACTIVE',
    version BIGINT UNSIGNED NOT NULL DEFAULT 1,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_mall_coupon_tpl_code (tenant_id, template_code),
    KEY idx_mall_coupon_tpl_merchant (tenant_id, merchant_id, status, id),
    CONSTRAINT chk_mall_coupon_tpl_vals CHECK (
        discount_type IN ('FIXED_AMOUNT', 'PERCENTAGE')
        AND funding_party IN ('PLATFORM', 'MERCHANT', 'SHARED')
        AND platform_share_bps BETWEEN 0 AND 10000
        AND threshold_cents >= 0
        AND discount_value > 0
        AND max_discount_cents >= 0
        AND total_quota > 0
        AND issued_qty >= 0
        AND issued_qty <= total_quota
        AND per_member_limit > 0
        AND valid_to > valid_from
        AND status IN ('ACTIVE', 'PAUSED', 'EXPIRED')
        AND version >= 1
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS mall_user_coupon (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    coupon_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    template_id BIGINT UNSIGNED NOT NULL,
    member_id BIGINT UNSIGNED NOT NULL,
    merchant_id BIGINT UNSIGNED NOT NULL DEFAULT 0,
    funding_party VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    platform_share_bps INT NOT NULL,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'AVAILABLE',
    locked_pay_order_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    used_pay_order_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    locked_at DATETIME(3) NULL,
    used_at DATETIME(3) NULL,
    valid_from DATETIME(3) NOT NULL,
    valid_to DATETIME(3) NOT NULL,
    version BIGINT UNSIGNED NOT NULL DEFAULT 1,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_mall_user_coupon_no (tenant_id, coupon_no),
    KEY idx_mall_user_coupon_member (tenant_id, member_id, status, id),
    KEY idx_mall_user_coupon_tpl_member (tenant_id, template_id, member_id),
    KEY idx_mall_user_coupon_locked (tenant_id, locked_pay_order_no),
    CONSTRAINT ck_mall_user_coupon_status CHECK (status IN ('AVAILABLE', 'LOCKED', 'USED', 'EXPIRED')),
    CONSTRAINT ck_mall_user_coupon_share CHECK (
        funding_party IN ('PLATFORM', 'MERCHANT', 'SHARED')
        AND platform_share_bps BETWEEN 0 AND 10000
    ),
    CONSTRAINT ck_mall_user_coupon_version CHECK (version >= 1)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS mall_pay_order (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    pay_order_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    idempotency_key VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    member_id BIGINT UNSIGNED NOT NULL,
    currency VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'CNY',
    goods_amount_cents BIGINT NOT NULL,
    shipping_amount_cents BIGINT NOT NULL DEFAULT 0,
    total_discount_cents BIGINT NOT NULL DEFAULT 0,
    platform_discount_cents BIGINT NOT NULL DEFAULT 0,
    merchant_discount_cents BIGINT NOT NULL DEFAULT 0,
    pay_amount_cents BIGINT NOT NULL,
    pay_channel VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    gateway_trade_no VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ledger_hold_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ledger_tx_id BIGINT NULL,
    coupon_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'UNPAID',
    expires_at DATETIME(3) NOT NULL,
    paid_at DATETIME(3) NULL,
    closed_at DATETIME(3) NULL,
    close_reason VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    version BIGINT UNSIGNED NOT NULL DEFAULT 1,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_mall_pay_order_no (tenant_id, pay_order_no),
    UNIQUE KEY uk_mall_pay_order_idem (tenant_id, member_id, idempotency_key),
    UNIQUE KEY uk_mall_pay_order_gw_trade (tenant_id, pay_channel, gateway_trade_no),
    KEY idx_mall_pay_order_member (tenant_id, member_id, id),
    KEY idx_mall_pay_order_status_exp (status, expires_at, id),
    CONSTRAINT chk_mall_pay_order_amt CHECK (
        goods_amount_cents >= 0
        AND shipping_amount_cents >= 0
        AND total_discount_cents >= 0
        AND platform_discount_cents >= 0
        AND merchant_discount_cents >= 0
        AND platform_discount_cents + merchant_discount_cents = total_discount_cents
        AND pay_amount_cents >= 0
        AND goods_amount_cents + shipping_amount_cents - total_discount_cents = pay_amount_cents
    ),
    CONSTRAINT ck_mall_pay_order_status CHECK (status IN ('UNPAID', 'PAID', 'CLOSED')),
    CONSTRAINT ck_mall_pay_order_version CHECK (version >= 1)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS mall_order (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    order_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    pay_order_id BIGINT UNSIGNED NOT NULL,
    pay_order_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    member_id BIGINT UNSIGNED NOT NULL,
    merchant_id BIGINT UNSIGNED NOT NULL,
    goods_amount_cents BIGINT NOT NULL,
    shipping_amount_cents BIGINT NOT NULL DEFAULT 0,
    total_discount_cents BIGINT NOT NULL DEFAULT 0,
    platform_discount_cents BIGINT NOT NULL DEFAULT 0,
    merchant_discount_cents BIGINT NOT NULL DEFAULT 0,
    payable_amount_cents BIGINT NOT NULL,
    refunded_amount_cents BIGINT NOT NULL DEFAULT 0,
    status VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'PENDING_PAYMENT',
    receiver_name VARCHAR(64) NOT NULL,
    receiver_mobile VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    receiver_address VARCHAR(512) NOT NULL,
    buyer_remark VARCHAR(255) NULL,
    pay_ledger_tx_id BIGINT NULL,
    settlement_ledger_tx_id BIGINT NULL,
    paid_at DATETIME(3) NULL,
    completed_at DATETIME(3) NULL,
    closed_at DATETIME(3) NULL,
    close_reason VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    version BIGINT UNSIGNED NOT NULL DEFAULT 1,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_mall_order_no (tenant_id, order_no),
    KEY idx_mall_order_pay (tenant_id, pay_order_no, id),
    KEY idx_mall_order_member (tenant_id, member_id, status, id),
    KEY idx_mall_order_merchant (tenant_id, merchant_id, status, id),
    CONSTRAINT chk_mall_order_amt CHECK (
        goods_amount_cents >= 0
        AND shipping_amount_cents >= 0
        AND total_discount_cents >= 0
        AND platform_discount_cents >= 0
        AND merchant_discount_cents >= 0
        AND platform_discount_cents + merchant_discount_cents = total_discount_cents
        AND payable_amount_cents >= 0
        AND refunded_amount_cents >= 0
        AND refunded_amount_cents <= payable_amount_cents
        AND goods_amount_cents + shipping_amount_cents - total_discount_cents = payable_amount_cents
    ),
    CONSTRAINT ck_mall_order_status CHECK (status IN ('PENDING_PAYMENT', 'PAID', 'SHIPPED', 'COMPLETED', 'CLOSED')),
    CONSTRAINT ck_mall_order_version CHECK (version >= 1)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS mall_order_item (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    order_id BIGINT UNSIGNED NOT NULL,
    order_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    pay_order_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    merchant_id BIGINT UNSIGNED NOT NULL,
    spu_id BIGINT UNSIGNED NOT NULL,
    sku_id BIGINT UNSIGNED NOT NULL,
    spu_title VARCHAR(200) NOT NULL,
    sku_name VARCHAR(200) NOT NULL,
    spec_snapshot_json JSON NOT NULL,
    item_type VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    warehouse_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    unit_price_cents BIGINT NOT NULL,
    quantity INT NOT NULL,
    line_subtotal_cents BIGINT NOT NULL,
    total_discount_cents BIGINT NOT NULL DEFAULT 0,
    platform_discount_cents BIGINT NOT NULL DEFAULT 0,
    merchant_discount_cents BIGINT NOT NULL DEFAULT 0,
    payable_amount_cents BIGINT NOT NULL,
    refunded_qty INT NOT NULL DEFAULT 0,
    refunded_amount_cents BIGINT NOT NULL DEFAULT 0,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    KEY idx_mall_order_item_order (tenant_id, order_id, id),
    KEY idx_mall_order_item_order_no (tenant_id, order_no, id),
    CONSTRAINT chk_mall_order_item_amt CHECK (
        unit_price_cents >= 0
        AND quantity > 0
        AND line_subtotal_cents = unit_price_cents * quantity
        AND total_discount_cents >= 0
        AND platform_discount_cents >= 0
        AND merchant_discount_cents >= 0
        AND platform_discount_cents + merchant_discount_cents = total_discount_cents
        AND payable_amount_cents >= 0
        AND line_subtotal_cents - total_discount_cents = payable_amount_cents
        AND refunded_qty >= 0
        AND refunded_qty <= quantity
        AND refunded_amount_cents >= 0
        AND refunded_amount_cents <= payable_amount_cents
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS mall_order_promo_allocation (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    pay_order_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    order_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    order_item_id BIGINT UNSIGNED NOT NULL,
    merchant_id BIGINT UNSIGNED NOT NULL,
    promo_type VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    promo_id BIGINT UNSIGNED NOT NULL,
    coupon_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    funding_party VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    platform_share_bps INT NOT NULL,
    total_discount_cents BIGINT NOT NULL,
    platform_bear_cents BIGINT NOT NULL,
    merchant_bear_cents BIGINT NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    KEY idx_mall_promo_alloc_order (tenant_id, order_no, order_item_id),
    KEY idx_mall_promo_alloc_pay (tenant_id, pay_order_no),
    CONSTRAINT chk_mall_promo_alloc_amt CHECK (
        platform_share_bps BETWEEN 0 AND 10000
        AND total_discount_cents >= 0
        AND platform_bear_cents >= 0
        AND merchant_bear_cents >= 0
        AND platform_bear_cents + merchant_bear_cents = total_discount_cents
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
