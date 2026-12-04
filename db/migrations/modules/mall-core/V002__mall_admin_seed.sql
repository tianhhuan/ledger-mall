SET time_zone = '+00:00';

SET @mall_admin_id = (SELECT id FROM sys_user WHERE username = 'admin');

INSERT INTO sys_menu (type, title, route_name, path, component_key, module_key, icon, sort, created_by, updated_by)
VALUES ('PAGE', '商城中心', 'MallCenter', '/mall/center', 'mall/center', 'mall', 'shopping-bag', 120,
        @mall_admin_id, @mall_admin_id)
ON DUPLICATE KEY UPDATE id = sys_menu.id;

SET @mall_center_id = (SELECT id FROM sys_menu WHERE route_name = 'MallCenter');

INSERT INTO sys_menu (parent_id, type, title, permission, visible, sort, module_key, created_by, updated_by)
VALUES
    (@mall_center_id, 'BUTTON', '读取商城会员', 'mall:member:read', 0, 10, 'mall', @mall_admin_id, @mall_admin_id),
    (@mall_center_id, 'BUTTON', '管理商城会员', 'mall:member:write', 0, 20, 'mall', @mall_admin_id, @mall_admin_id),
    (@mall_center_id, 'BUTTON', '读取商城商户', 'mall:merchant:read', 0, 30, 'mall', @mall_admin_id, @mall_admin_id)
ON DUPLICATE KEY UPDATE id = sys_menu.id;

INSERT INTO sys_role_menu (role_id, menu_id)
SELECT role.id, menu.id
FROM sys_role AS role
JOIN sys_menu AS menu ON menu.id = @mall_center_id OR menu.parent_id = @mall_center_id
WHERE role.code = 'SUPER_ADMIN'
ON DUPLICATE KEY UPDATE menu_id = sys_role_menu.menu_id;
