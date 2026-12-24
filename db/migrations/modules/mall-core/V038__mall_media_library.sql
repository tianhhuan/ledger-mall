SET time_zone = '+00:00';

-- Opt-in only. Existing uploads, including evidence and onboarding files, stay private to the library.
ALTER TABLE mall_media_asset
    ADD COLUMN library_category VARCHAR(64) NULL,
    ADD KEY idx_media_library (tenant_id, owner_type, owner_id, status, library_category, id),
    ADD KEY idx_media_url (tenant_id, url(512));

ALTER TABLE mall_spu ADD KEY idx_spu_media (tenant_id, main_image_url);
ALTER TABLE mall_ops_slot ADD KEY idx_slot_media (tenant_id, image_url);
