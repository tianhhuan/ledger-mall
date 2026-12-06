SET time_zone = '+00:00';

CREATE TABLE IF NOT EXISTS mall_media_asset (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    asset_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    owner_type VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    owner_id BIGINT UNSIGNED NOT NULL,
    object_key VARCHAR(512) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    file_name VARCHAR(255) NOT NULL,
    content_type VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    size_bytes BIGINT NOT NULL,
    url VARCHAR(1024) NOT NULL,
    storage_provider VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'ACTIVE',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_mall_media_asset_no (tenant_id, asset_no),
    UNIQUE KEY uk_mall_media_object_key (tenant_id, object_key),
    KEY idx_mall_media_owner (tenant_id, owner_type, owner_id, id),
    CONSTRAINT chk_mall_media_owner CHECK (owner_type IN ('MEMBER', 'MERCHANT', 'ADMIN', 'SYSTEM')),
    CONSTRAINT chk_mall_media_size CHECK (size_bytes > 0),
    CONSTRAINT chk_mall_media_status CHECK (status IN ('PENDING', 'ACTIVE', 'DELETED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS mall_region (
    id BIGINT UNSIGNED NOT NULL,
    parent_id BIGINT UNSIGNED NOT NULL DEFAULT 0,
    level TINYINT UNSIGNED NOT NULL,
    area_code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT '',
    name VARCHAR(100) NOT NULL,
    merger_name VARCHAR(255) NOT NULL DEFAULT '',
    lng VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT '',
    lat VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT '',
    sort_order INT NOT NULL DEFAULT 0,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'ACTIVE',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    KEY idx_mall_region_parent (parent_id, sort_order, id),
    KEY idx_mall_region_level (level, sort_order, id),
    KEY idx_mall_region_area_code (area_code),
    CONSTRAINT chk_mall_region_level CHECK (level BETWEEN 1 AND 3),
    CONSTRAINT chk_mall_region_status CHECK (status IN ('ACTIVE', 'DISABLED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS mall_member_address (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    member_id BIGINT UNSIGNED NOT NULL,
    receiver_name VARCHAR(64) NOT NULL,
    receiver_mobile VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    province_id BIGINT UNSIGNED NOT NULL,
    province_name VARCHAR(100) NOT NULL,
    province_code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT '',
    city_id BIGINT UNSIGNED NOT NULL,
    city_name VARCHAR(100) NOT NULL,
    city_code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT '',
    district_id BIGINT UNSIGNED NOT NULL,
    district_name VARCHAR(100) NOT NULL,
    district_code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT '',
    detail_address VARCHAR(255) NOT NULL,
    postal_code VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NULL,
    is_default TINYINT(1) NOT NULL DEFAULT 0,
    version BIGINT UNSIGNED NOT NULL DEFAULT 1,
    deleted_at DATETIME(3) NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    KEY idx_mall_addr_member (tenant_id, member_id, deleted_at, is_default DESC, updated_at DESC, id DESC),
    CONSTRAINT chk_mall_addr_default CHECK (is_default IN (0, 1)),
    CONSTRAINT chk_mall_addr_version CHECK (version >= 1)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

ALTER TABLE mall_order
    ADD COLUMN receiver_address_id BIGINT UNSIGNED NULL AFTER receiver_address,
    ADD COLUMN receiver_province VARCHAR(100) NULL AFTER receiver_address_id,
    ADD COLUMN receiver_city VARCHAR(100) NULL AFTER receiver_province,
    ADD COLUMN receiver_district VARCHAR(100) NULL AFTER receiver_city,
    ADD COLUMN receiver_region_code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NULL AFTER receiver_district;

CREATE TABLE IF NOT EXISTS mall_express_carrier (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    name VARCHAR(100) NOT NULL,
    requires_phone_tail4 TINYINT(1) NOT NULL DEFAULT 0,
    sort_order INT NOT NULL DEFAULT 0,
    is_show TINYINT(1) NOT NULL DEFAULT 1,
    enabled TINYINT(1) NOT NULL DEFAULT 1,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_mall_express_carrier_code (code),
    KEY idx_mall_express_carrier_show (enabled, is_show, sort_order, id),
    CONSTRAINT chk_mall_express_tail4 CHECK (requires_phone_tail4 IN (0, 1)),
    CONSTRAINT chk_mall_express_show CHECK (is_show IN (0, 1)),
    CONSTRAINT chk_mall_express_enabled CHECK (enabled IN (0, 1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

ALTER TABLE mall_shipment
    ADD COLUMN delivered_at DATETIME(3) NULL AFTER shipped_at,
    ADD COLUMN last_tracked_at DATETIME(3) NULL AFTER delivered_at;

ALTER TABLE mall_merchant
    ADD COLUMN logo_url VARCHAR(512) NULL AFTER ledger_account_no,
    ADD COLUMN banner_url VARCHAR(512) NULL AFTER logo_url,
    ADD COLUMN shop_description VARCHAR(500) NULL AFTER banner_url;

CREATE TABLE IF NOT EXISTS mall_member_favorite (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    member_id BIGINT UNSIGNED NOT NULL,
    spu_id BIGINT UNSIGNED NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_mall_fav_member_spu (tenant_id, member_id, spu_id),
    KEY idx_mall_fav_member_time (tenant_id, member_id, created_at DESC, id DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
