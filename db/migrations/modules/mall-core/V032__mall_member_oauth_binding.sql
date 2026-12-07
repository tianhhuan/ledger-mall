SET time_zone = '+00:00';

CREATE TABLE IF NOT EXISTS mall_member_oauth_binding (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'default',
    member_id BIGINT UNSIGNED NOT NULL,
    provider VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    app_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    open_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    union_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL,
    nickname VARCHAR(128) NULL,
    avatar_url VARCHAR(512) NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_mall_oauth_provider_openid (tenant_id, provider, app_id, open_id),
    UNIQUE KEY uk_mall_oauth_member_provider (tenant_id, member_id, provider, app_id),
    KEY idx_mall_oauth_unionid (tenant_id, union_id),
    CONSTRAINT ck_mall_oauth_provider CHECK (provider IN ('WECHAT_MP', 'WECHAT_MINIAPP'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
