SET time_zone = '+00:00';

SET @mall_admin_id = (SELECT id FROM sys_user WHERE username = 'admin');
SET @mall_center_id = (SELECT id FROM sys_menu WHERE route_name = 'MallCenter');

INSERT INTO sys_menu (parent_id, type, title, permission, visible, sort, module_key, created_by, updated_by)
VALUES
    (@mall_center_id, 'BUTTON', '读取秒杀活动', 'mall:seckill:read', 0, 350, 'mall', @mall_admin_id, @mall_admin_id),
    (@mall_center_id, 'BUTTON', '管理秒杀活动', 'mall:seckill:write', 0, 360, 'mall', @mall_admin_id, @mall_admin_id),
    (@mall_center_id, 'BUTTON', '读取分销配置与分佣', 'mall:distribution:read', 0, 370, 'mall', @mall_admin_id, @mall_admin_id),
    (@mall_center_id, 'BUTTON', '管理分销配置', 'mall:distribution:write', 0, 380, 'mall', @mall_admin_id, @mall_admin_id),
    (@mall_center_id, 'BUTTON', '读取轻运营位与协议', 'mall:ops-config:read', 0, 390, 'mall', @mall_admin_id, @mall_admin_id),
    (@mall_center_id, 'BUTTON', '管理轻运营位与协议', 'mall:ops-config:write', 0, 400, 'mall', @mall_admin_id, @mall_admin_id)
ON DUPLICATE KEY UPDATE id = sys_menu.id;

INSERT INTO sys_role_menu (role_id, menu_id)
SELECT role.id, menu.id
FROM sys_role AS role
JOIN sys_menu AS menu ON menu.parent_id = @mall_center_id
WHERE role.code = 'SUPER_ADMIN'
ON DUPLICATE KEY UPDATE menu_id = sys_role_menu.menu_id;
