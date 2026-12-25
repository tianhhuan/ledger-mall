SET time_zone = '+00:00';

-- Failure lifecycle columns, refund linkage and terminal-state indexes
ALTER TABLE mall_group_buy_group
    ADD COLUMN failed_at DATETIME(3) NULL AFTER succeeded_at,
    ADD COLUMN failure_reason VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL AFTER failed_at,
    ADD KEY idx_mall_gb_group_expire (tenant_id, status, expires_at, id);

ALTER TABLE mall_group_buy_participant
    DROP CHECK chk_mall_gb_part_vals,
    ADD COLUMN after_sale_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL AFTER release_reason,
    ADD COLUMN refunded_at DATETIME(3) NULL AFTER after_sale_no,
    ADD COLUMN refund_failure_reason VARCHAR(500) NULL AFTER refunded_at,
    ADD CONSTRAINT chk_mall_gb_part_vals CHECK (
        quantity > 0
        AND unit_price_cents >= 0
        AND is_leader IN (0, 1)
        AND status IN (
            'RESERVED', 'PAID', 'SUCCESS', 'RELEASED',
            'REFUNDING', 'REFUNDED', 'REFUND_FAILED'
        )
    ),
    ADD KEY idx_mall_gb_part_refund (tenant_id, status, id);
