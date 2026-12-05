SET time_zone = '+00:00';

ALTER TABLE mall_after_sale
    ADD COLUMN payable_deduct_cents BIGINT NOT NULL DEFAULT 0 AFTER refund_commission_cents,
    ADD COLUMN receivable_advance_cents BIGINT NOT NULL DEFAULT 0 AFTER payable_deduct_cents,
    ADD COLUMN receivable_advance_flag TINYINT(1) NOT NULL DEFAULT 0 AFTER receivable_advance_cents,
    ADD CONSTRAINT chk_mall_after_sale_advance CHECK (
        payable_deduct_cents >= 0
        AND receivable_advance_cents >= 0
        AND receivable_advance_flag IN (0, 1)
    );
