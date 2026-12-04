SET time_zone = '+00:00';

SET @mall_admin_id = (SELECT id FROM sys_user WHERE username = 'admin');
SET @mall_center_id = (SELECT id FROM sys_menu WHERE route_name = 'MallCenter');

INSERT INTO sys_menu (parent_id, type, title, permission, visible, sort, module_key, created_by, updated_by)
VALUES
    (@mall_center_id, 'BUTTON', '读取商城优惠券', 'mall:coupon:read', 0, 110, 'mall', @mall_admin_id, @mall_admin_id),
    (@mall_center_id, 'BUTTON', '管理商城优惠券', 'mall:coupon:write', 0, 120, 'mall', @mall_admin_id, @mall_admin_id),
    (@mall_center_id, 'BUTTON', '读取商城订单', 'mall:order:read', 0, 130, 'mall', @mall_admin_id, @mall_admin_id),
    (@mall_center_id, 'BUTTON', '管理商城订单', 'mall:order:write', 0, 140, 'mall', @mall_admin_id, @mall_admin_id)
ON DUPLICATE KEY UPDATE id = sys_menu.id;

INSERT INTO sys_role_menu (role_id, menu_id)
SELECT role.id, menu.id
FROM sys_role AS role
JOIN sys_menu AS menu ON menu.parent_id = @mall_center_id
WHERE role.code = 'SUPER_ADMIN'
ON DUPLICATE KEY UPDATE menu_id = sys_role_menu.menu_id;
