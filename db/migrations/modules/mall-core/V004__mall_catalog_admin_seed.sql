SET time_zone = '+00:00';

SET @mall_admin_id = (SELECT id FROM sys_user WHERE username = 'admin');
SET @mall_center_id = (SELECT id FROM sys_menu WHERE route_name = 'MallCenter');

INSERT INTO sys_menu (parent_id, type, title, permission, visible, sort, module_key, created_by, updated_by)
VALUES
    (@mall_center_id, 'BUTTON', '读取商城类目', 'mall:category:read', 0, 40, 'mall', @mall_admin_id, @mall_admin_id),
    (@mall_center_id, 'BUTTON', '管理商城类目', 'mall:category:write', 0, 50, 'mall', @mall_admin_id, @mall_admin_id),
    (@mall_center_id, 'BUTTON', '读取商城商品', 'mall:product:read', 0, 60, 'mall', @mall_admin_id, @mall_admin_id),
    (@mall_center_id, 'BUTTON', '管理商城商品', 'mall:product:write', 0, 70, 'mall', @mall_admin_id, @mall_admin_id),
    (@mall_center_id, 'BUTTON', '审核商城商品', 'mall:product:audit', 0, 80, 'mall', @mall_admin_id, @mall_admin_id),
    (@mall_center_id, 'BUTTON', '读取商城库存', 'mall:inventory:read', 0, 90, 'mall', @mall_admin_id, @mall_admin_id),
    (@mall_center_id, 'BUTTON', '调整商城库存', 'mall:inventory:write', 0, 100, 'mall', @mall_admin_id, @mall_admin_id)
ON DUPLICATE KEY UPDATE id = sys_menu.id;

INSERT INTO sys_role_menu (role_id, menu_id)
SELECT role.id, menu.id
FROM sys_role AS role
JOIN sys_menu AS menu ON menu.parent_id = @mall_center_id
WHERE role.code = 'SUPER_ADMIN'
ON DUPLICATE KEY UPDATE menu_id = sys_role_menu.menu_id;
