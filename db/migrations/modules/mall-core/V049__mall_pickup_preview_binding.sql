SET time_zone = '+00:00';

-- The successful lookup audit ID is the preview reference. Pre-upgrade rows
-- lack a snapshot and cannot be used to confirm; a fresh lookup is required.
ALTER TABLE mall_pickup_verify_log
    ADD COLUMN order_version BIGINT UNSIGNED NULL AFTER credential_id,
    ADD COLUMN staff_version BIGINT UNSIGNED NULL AFTER order_version,
    ADD COLUMN store_version BIGINT UNSIGNED NULL AFTER staff_version,
    ADD KEY idx_pickup_latest_lookup (tenant_id, actor_merchant_id, operator_id, action, id DESC);
