-- 系统参数菜单（此前页面已存在但 sys_menu 无记录，导致入口不可达）
-- 归属：系统设置 /system

SET @system_parent_id = COALESCE((
    SELECT menu_id FROM sys_menu WHERE path = '/system' AND parent_id = 0 ORDER BY menu_id LIMIT 1
), 5);

INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark)
SELECT '系统参数', @system_parent_id, 4, 'config', 'system/config/index', NULL, 1, 0, 'C', '0', '0', 'system:config:list', 'tool', 'admin', NOW(), '系统参数菜单'
WHERE NOT EXISTS (
    SELECT 1 FROM sys_menu WHERE component = 'system/config/index' AND menu_type = 'C'
);

SET @config_menu_id = (
    SELECT menu_id FROM sys_menu WHERE component = 'system/config/index' AND menu_type = 'C' ORDER BY menu_id LIMIT 1
);

INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark)
SELECT '参数查询', @config_menu_id, 1, '', '', NULL, 1, 0, 'F', '0', '0', 'system:config:query', '#', 'admin', NOW(), ''
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'system:config:query');

INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark)
SELECT '参数新增', @config_menu_id, 2, '', '', NULL, 1, 0, 'F', '0', '0', 'system:config:add', '#', 'admin', NOW(), ''
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'system:config:add');

INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark)
SELECT '参数修改', @config_menu_id, 3, '', '', NULL, 1, 0, 'F', '0', '0', 'system:config:edit', '#', 'admin', NOW(), ''
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'system:config:edit');

INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark)
SELECT '参数删除', @config_menu_id, 4, '', '', NULL, 1, 0, 'F', '0', '0', 'system:config:remove', '#', 'admin', NOW(), ''
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'system:config:remove');

-- 出库报表菜单
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark)
SELECT '报表管理', 0, 60, 'report', 'Layout', NULL, 1, 0, 'M', '0', '0', NULL, 'chart', 'admin', NOW(), '报表管理目录'
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE path = 'report' AND parent_id = 0);

SET @report_parent_id = (
    SELECT menu_id FROM sys_menu WHERE path = 'report' AND parent_id = 0 ORDER BY menu_id LIMIT 1
);

INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark)
SELECT '出库报表', @report_parent_id, 1, 'stock', 'report/stock/index', NULL, 1, 0, 'C', '0', '0', 'report:stock:list', 'chart', 'admin', NOW(), '出库明细报表'
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE component = 'report/stock/index' AND menu_type = 'C');