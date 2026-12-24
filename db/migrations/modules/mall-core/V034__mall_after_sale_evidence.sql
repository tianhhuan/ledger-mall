SET time_zone = '+00:00';

ALTER TABLE mall_after_sale
    ADD COLUMN evidence_urls_json JSON NULL AFTER description;
