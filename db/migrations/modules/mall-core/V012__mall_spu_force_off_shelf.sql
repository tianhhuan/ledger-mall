SET time_zone = '+00:00';

ALTER TABLE mall_spu
    DROP CHECK ck_mall_spu_sale_status,
    ADD CONSTRAINT ck_mall_spu_sale_status CHECK (sale_status IN ('DRAFT', 'ON_SALE', 'OFF_SALE', 'FORCE_OFF_SHELF'));
