SET time_zone = '+00:00';

INSERT INTO mall_risk_config (
    tenant_id, register_captcha_enabled, seckill_captcha_enabled,
    login_fail_captcha_threshold, login_fail_window_seconds, captcha_ttl_seconds
) VALUES ('default', FALSE, FALSE, 3, 900, 300)
ON DUPLICATE KEY UPDATE id = mall_risk_config.id;

SET @mall_admin_id = (SELECT id FROM sys_user WHERE username = 'admin');
SET @mall_center_id = (SELECT id FROM sys_menu WHERE route_name = 'MallCenter');

INSERT INTO sys_menu (parent_id, type, title, permission, visible, sort, module_key, created_by, updated_by)
VALUES
    (@mall_center_id, 'BUTTON', '读取风控黑名单与限流策略', 'mall:risk:read', 0, 450, 'mall', @mall_admin_id, @mall_admin_id),
    (@mall_center_id, 'BUTTON', '管理风控黑名单与验证码开关', 'mall:risk:write', 0, 460, 'mall', @mall_admin_id, @mall_admin_id)
ON DUPLICATE KEY UPDATE id = sys_menu.id;

INSERT INTO sys_role_menu (role_id, menu_id)
SELECT role.id, menu.id
FROM sys_role AS role
JOIN sys_menu AS menu ON menu.parent_id = @mall_center_id
WHERE role.code = 'SUPER_ADMIN'
ON DUPLICATE KEY UPDATE menu_id = sys_role_menu.menu_id;
