SET time_zone = '+00:00';

ALTER TABLE mall_b2c_member_tier
    ADD COLUMN tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default' AFTER id,
    DROP INDEX uk_b2c_tier_code,
    DROP INDEX idx_b2c_tier_growth,
    ADD UNIQUE KEY uk_b2c_tier_code (tenant_id, tier_code),
    ADD KEY idx_b2c_tier_growth (tenant_id, status, min_growth_value, sort_order);

ALTER TABLE mall_b2c_member_account
    ADD COLUMN tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default' FIRST,
    ADD KEY idx_b2c_acc_tenant_member (tenant_id, member_id);

ALTER TABLE mall_b2c_points_ledger
    ADD COLUMN tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default' AFTER id,
    DROP INDEX uk_b2c_points_idem,
    DROP INDEX idx_b2c_points_member_time,
    DROP CHECK chk_b2c_points_type,
    ADD UNIQUE KEY uk_b2c_points_idem (tenant_id, idempotency_key),
    ADD KEY idx_b2c_points_member_time (tenant_id, member_id, created_at DESC, id DESC),
    ADD CONSTRAINT chk_b2c_points_type CHECK (
        change_type IN (
            'ORDER_EARN',
            'AFTERSALE_CLAWBACK',
            'COUPON_REDEEM',
            'ADMIN_ADJUST',
            'ORDER_DEDUCT',
            'ORDER_DEDUCT_REFUND'
        )
        AND balance_after >= 0
    );
