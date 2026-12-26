SET time_zone = '+00:00';

-- NULL identifies the Admin realm. Before J1 only Merchant could verify;
-- use 0 for historical failures without an attributable store.
ALTER TABLE mall_pickup_verify_log
    ADD COLUMN actor_merchant_id BIGINT UNSIGNED NULL AFTER operator_id,
    ADD KEY idx_pickup_actor_failures (tenant_id, actor_merchant_id, operator_id, result, created_at);

UPDATE mall_pickup_verify_log l
LEFT JOIN mall_pickup_staff st ON st.tenant_id = l.tenant_id AND st.id = l.staff_id
SET l.actor_merchant_id = COALESCE(st.merchant_id, 0);

SET @mall_admin_id = (SELECT id FROM sys_user WHERE username = 'admin');
SET @mall_center_id = (SELECT id FROM sys_menu WHERE route_name = 'MallCenter');
INSERT INTO sys_menu (parent_id, type, title, permission, visible, sort, module_key, created_by, updated_by)
VALUES (@mall_center_id, 'BUTTON', '自营门店核销与审计', 'mall:pickup:verify', 0, 371, 'mall', @mall_admin_id, @mall_admin_id)
ON DUPLICATE KEY UPDATE id = sys_menu.id;

INSERT INTO sys_role_menu (role_id, menu_id)
SELECT r.id, m.id FROM sys_role r JOIN sys_menu m ON m.permission = 'mall:pickup:verify'
WHERE r.code = 'SUPER_ADMIN'
ON DUPLICATE KEY UPDATE menu_id = sys_role_menu.menu_id;
