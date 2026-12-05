SET time_zone = '+00:00';

SET @mall_admin_id = (SELECT id FROM sys_user WHERE username = 'admin');
SET @mall_center_id = (SELECT id FROM sys_menu WHERE route_name = 'MallCenter');

INSERT INTO sys_menu (parent_id, type, title, permission, visible, sort, module_key, created_by, updated_by)
VALUES
    (@mall_center_id, 'BUTTON', '管理商城商户', 'mall:merchant:write', 0, 220, 'mall-b2b2c', @mall_admin_id, @mall_admin_id),
    (@mall_center_id, 'BUTTON', '审核商城商户入驻', 'mall:merchant:audit', 0, 230, 'mall-b2b2c', @mall_admin_id, @mall_admin_id),
    (@mall_center_id, 'BUTTON', '读取商户结算单', 'mall:settlement:read', 0, 240, 'mall-b2b2c', @mall_admin_id, @mall_admin_id),
    (@mall_center_id, 'BUTTON', '生成商户结算单', 'mall:settlement:write', 0, 250, 'mall-b2b2c', @mall_admin_id, @mall_admin_id),
    (@mall_center_id, 'BUTTON', '审核商户提现打款', 'mall:settlement:payout', 0, 260, 'mall-b2b2c', @mall_admin_id, @mall_admin_id)
ON DUPLICATE KEY UPDATE id = sys_menu.id;

INSERT INTO sys_role_menu (role_id, menu_id)
SELECT role.id, menu.id
FROM sys_role AS role
JOIN sys_menu AS menu ON menu.module_key = 'mall-b2b2c'
WHERE role.code = 'SUPER_ADMIN'
ON DUPLICATE KEY UPDATE menu_id = sys_role_menu.menu_id;
