SET time_zone = '+00:00';

CREATE TABLE mall_article_category (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    name VARCHAR(60) NOT NULL,
    UNIQUE KEY uk_article_category (tenant_id, name),
    UNIQUE KEY uk_article_category_tenant (tenant_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE mall_article (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    category_id BIGINT UNSIGNED NOT NULL,
    kind VARCHAR(16) NOT NULL,
    title VARCHAR(120) NOT NULL,
    blocks JSON NOT NULL,
    spu_id BIGINT UNSIGNED NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'DRAFT',
    version INT NOT NULL DEFAULT 1,
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    KEY idx_article_public (tenant_id, status, kind, updated_at, id),
    CONSTRAINT fk_article_category FOREIGN KEY (tenant_id, category_id) REFERENCES mall_article_category (tenant_id, id),
    CHECK (status IN ('DRAFT','PUBLISHED','OFFLINE')),
    CHECK (kind IN ('ARTICLE','NOTICE','HELP'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE mall_article_image (
    article_id BIGINT UNSIGNED NOT NULL,
    asset_id BIGINT UNSIGNED NOT NULL,
    PRIMARY KEY (article_id, asset_id),
    KEY idx_article_asset (asset_id),
    FOREIGN KEY (article_id) REFERENCES mall_article (id),
    FOREIGN KEY (asset_id) REFERENCES mall_media_asset (id)
) ENGINE=InnoDB;
