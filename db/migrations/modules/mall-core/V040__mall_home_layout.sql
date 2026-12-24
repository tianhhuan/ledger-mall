SET time_zone = '+00:00';

-- merchant_id=0 is the platform. Revision 0 in the image index denotes the mutable draft.
CREATE TABLE mall_layout (
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    merchant_id BIGINT UNSIGNED NOT NULL,
    draft_version INT UNSIGNED NOT NULL DEFAULT 0,
    live_version INT UNSIGNED NOT NULL DEFAULT 0,
    draft JSON NULL,
    PRIMARY KEY (tenant_id, merchant_id)
) ENGINE=InnoDB;

CREATE TABLE mall_layout_release (
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    merchant_id BIGINT UNSIGNED NOT NULL,
    revision INT UNSIGNED NOT NULL,
    snapshot JSON NOT NULL,
    action VARCHAR(16) NOT NULL,
    source_version INT UNSIGNED NOT NULL,
    operator_id BIGINT UNSIGNED NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (tenant_id, merchant_id, revision),
    CHECK (revision > 0 AND action IN ('PUBLISH','ROLLBACK'))
) ENGINE=InnoDB;

CREATE TABLE mall_layout_image (
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    merchant_id BIGINT UNSIGNED NOT NULL,
    revision INT UNSIGNED NOT NULL,
    asset_id BIGINT UNSIGNED NOT NULL,
    PRIMARY KEY (tenant_id, merchant_id, revision, asset_id),
    KEY idx_layout_image (asset_id),
    FOREIGN KEY (asset_id) REFERENCES mall_media_asset (id)
) ENGINE=InnoDB;
