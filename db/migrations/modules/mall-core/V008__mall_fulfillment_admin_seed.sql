SET time_zone = '+00:00';

SET @mall_admin_id = (SELECT id FROM sys_user WHERE username = 'admin');
SET @mall_center_id = (SELECT id FROM sys_menu WHERE route_name = 'MallCenter');

INSERT INTO sys_menu (parent_id, type, title, permission, visible, sort, module_key, created_by, updated_by)
VALUES
    (@mall_center_id, 'BUTTON', '读取商城运费模板', 'mall:shipping:read', 0, 150, 'mall', @mall_admin_id, @mall_admin_id),
    (@mall_center_id, 'BUTTON', '管理商城运费模板', 'mall:shipping:write', 0, 160, 'mall', @mall_admin_id, @mall_admin_id),
    (@mall_center_id, 'BUTTON', '读取商城发货单', 'mall:shipment:read', 0, 170, 'mall', @mall_admin_id, @mall_admin_id),
    (@mall_center_id, 'BUTTON', '管理商城发货单', 'mall:shipment:write', 0, 180, 'mall', @mall_admin_id, @mall_admin_id),
    (@mall_center_id, 'BUTTON', '读取商城售后单', 'mall:after-sale:read', 0, 190, 'mall', @mall_admin_id, @mall_admin_id),
    (@mall_center_id, 'BUTTON', '处理商城售后单', 'mall:after-sale:write', 0, 200, 'mall', @mall_admin_id, @mall_admin_id),
    (@mall_center_id, 'BUTTON', '仲裁商城售后单', 'mall:after-sale:arbitrate', 0, 210, 'mall', @mall_admin_id, @mall_admin_id)
ON DUPLICATE KEY UPDATE id = sys_menu.id;

INSERT INTO sys_role_menu (role_id, menu_id)
SELECT role.id, menu.id
FROM sys_role AS role
JOIN sys_menu AS menu ON menu.parent_id = @mall_center_id
WHERE role.code = 'SUPER_ADMIN'
ON DUPLICATE KEY UPDATE menu_id = sys_role_menu.menu_id;
