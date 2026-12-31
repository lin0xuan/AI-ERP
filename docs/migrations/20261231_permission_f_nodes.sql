-- 权限码 F 节点补全迁移（H-03 A 面：角色可勾选授权）
-- 只插入 menu_type = F 的按钮权限节点，绝不写入角色菜单授权关系表；
-- 升级后须由超级管理员在【系统设置 -> 角色管理】中为对应角色勾选新增权限节点。
-- 本脚本幂等，可重复执行。

-- api:returned:list
SET @perm_parent_0 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 204 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '售后单查询', @perm_parent_0, 1, '', '', NULL, 1, 0, 'F', '0', '0', 'api:returned:list', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'api:returned:list');

-- api:returned:processing
SET @perm_parent_1 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 204 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '售后单售后处理', @perm_parent_1, 2, '', '', NULL, 1, 0, 'F', '0', '0', 'api:returned:processing', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'api:returned:processing');

-- api:returned:pushErp
SET @perm_parent_2 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 204 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '售后单推送ERP', @perm_parent_2, 3, '', '', NULL, 1, 0, 'F', '0', '0', 'api:returned:pushErp', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'api:returned:pushErp');

-- api:returned:query
SET @perm_parent_3 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 204 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '售后单详情', @perm_parent_3, 4, '', '', NULL, 1, 0, 'F', '0', '0', 'api:returned:query', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'api:returned:query');

-- crossborder:platform:list
SET @perm_parent_4 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 3 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '跨境平台查询', @perm_parent_4, 5, '', '', NULL, 1, 0, 'F', '0', '0', 'crossborder:platform:list', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'crossborder:platform:list');

-- crossborder:platform:operate
SET @perm_parent_5 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 3 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '跨境平台库存与履约操作', @perm_parent_5, 6, '', '', NULL, 1, 0, 'F', '0', '0', 'crossborder:platform:operate', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'crossborder:platform:operate');

-- goods:brand:add
SET @perm_parent_6 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 410 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '商品品牌新增', @perm_parent_6, 7, '', '', NULL, 1, 0, 'F', '0', '0', 'goods:brand:add', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'goods:brand:add');

-- goods:brand:edit
SET @perm_parent_7 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 410 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '商品品牌修改', @perm_parent_7, 8, '', '', NULL, 1, 0, 'F', '0', '0', 'goods:brand:edit', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'goods:brand:edit');

-- goods:brand:list
SET @perm_parent_8 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 410 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '商品品牌查询', @perm_parent_8, 9, '', '', NULL, 1, 0, 'F', '0', '0', 'goods:brand:list', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'goods:brand:list');

-- goods:brand:query
SET @perm_parent_9 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 410 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '商品品牌详情', @perm_parent_9, 10, '', '', NULL, 1, 0, 'F', '0', '0', 'goods:brand:query', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'goods:brand:query');

-- goods:brand:remove
SET @perm_parent_10 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 410 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '商品品牌删除', @perm_parent_10, 11, '', '', NULL, 1, 0, 'F', '0', '0', 'goods:brand:remove', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'goods:brand:remove');

-- goods:category:add
SET @perm_parent_11 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 409 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '商品分类新增', @perm_parent_11, 12, '', '', NULL, 1, 0, 'F', '0', '0', 'goods:category:add', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'goods:category:add');

-- goods:category:edit
SET @perm_parent_12 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 409 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '商品分类修改', @perm_parent_12, 13, '', '', NULL, 1, 0, 'F', '0', '0', 'goods:category:edit', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'goods:category:edit');

-- goods:category:list
SET @perm_parent_13 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 409 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '商品分类查询', @perm_parent_13, 14, '', '', NULL, 1, 0, 'F', '0', '0', 'goods:category:list', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'goods:category:list');

-- goods:category:query
SET @perm_parent_14 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 409 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '商品分类详情', @perm_parent_14, 15, '', '', NULL, 1, 0, 'F', '0', '0', 'goods:category:query', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'goods:category:query');

-- goods:category:remove
SET @perm_parent_15 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 409 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '商品分类删除', @perm_parent_15, 16, '', '', NULL, 1, 0, 'F', '0', '0', 'goods:category:remove', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'goods:category:remove');

-- goods:goods:add
SET @perm_parent_16 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 401 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '商品新增', @perm_parent_16, 17, '', '', NULL, 1, 0, 'F', '0', '0', 'goods:goods:add', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'goods:goods:add');

-- goods:goods:edit
SET @perm_parent_17 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 401 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '商品修改', @perm_parent_17, 18, '', '', NULL, 1, 0, 'F', '0', '0', 'goods:goods:edit', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'goods:goods:edit');

-- goods:goods:list
SET @perm_parent_18 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 401 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '商品查询', @perm_parent_18, 19, '', '', NULL, 1, 0, 'F', '0', '0', 'goods:goods:list', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'goods:goods:list');

-- goods:goods:query
SET @perm_parent_19 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 401 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '商品详情', @perm_parent_19, 20, '', '', NULL, 1, 0, 'F', '0', '0', 'goods:goods:query', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'goods:goods:query');

-- goods:goods:remove
SET @perm_parent_20 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 401 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '商品删除', @perm_parent_20, 21, '', '', NULL, 1, 0, 'F', '0', '0', 'goods:goods:remove', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'goods:goods:remove');

-- logistics:company:add
SET @perm_parent_21 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 888 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '快递公司新增', @perm_parent_21, 22, '', '', NULL, 1, 0, 'F', '0', '0', 'logistics:company:add', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'logistics:company:add');

-- logistics:company:edit
SET @perm_parent_22 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 888 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '快递公司修改', @perm_parent_22, 23, '', '', NULL, 1, 0, 'F', '0', '0', 'logistics:company:edit', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'logistics:company:edit');

-- logistics:company:list
SET @perm_parent_23 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 888 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '快递公司查询', @perm_parent_23, 24, '', '', NULL, 1, 0, 'F', '0', '0', 'logistics:company:list', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'logistics:company:list');

-- logistics:company:query
SET @perm_parent_24 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 888 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '快递公司详情', @perm_parent_24, 25, '', '', NULL, 1, 0, 'F', '0', '0', 'logistics:company:query', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'logistics:company:query');

-- logistics:company:remove
SET @perm_parent_25 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 888 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '快递公司删除', @perm_parent_25, 26, '', '', NULL, 1, 0, 'F', '0', '0', 'logistics:company:remove', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'logistics:company:remove');

-- marketing:discount:add
SET @perm_parent_26 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 1 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '营销折扣新增', @perm_parent_26, 27, '', '', NULL, 1, 0, 'F', '0', '0', 'marketing:discount:add', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'marketing:discount:add');

-- marketing:discount:audit
SET @perm_parent_27 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 1 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '营销折扣审核', @perm_parent_27, 28, '', '', NULL, 1, 0, 'F', '0', '0', 'marketing:discount:audit', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'marketing:discount:audit');

-- marketing:discount:list
SET @perm_parent_28 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 1 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '营销折扣查询', @perm_parent_28, 29, '', '', NULL, 1, 0, 'F', '0', '0', 'marketing:discount:list', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'marketing:discount:list');

-- marketing:discount:query
SET @perm_parent_29 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 1 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '营销折扣详情', @perm_parent_29, 30, '', '', NULL, 1, 0, 'F', '0', '0', 'marketing:discount:query', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'marketing:discount:query');

-- marketing:discount:remove
SET @perm_parent_30 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 1 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '营销折扣删除', @perm_parent_30, 31, '', '', NULL, 1, 0, 'F', '0', '0', 'marketing:discount:remove', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'marketing:discount:remove');

-- order:item:edit
SET @perm_parent_31 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 193 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '订单明细修改', @perm_parent_31, 32, '', '', NULL, 1, 0, 'F', '0', '0', 'order:item:edit', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'order:item:edit');

-- order:item:list
SET @perm_parent_32 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 193 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '订单明细查询', @perm_parent_32, 33, '', '', NULL, 1, 0, 'F', '0', '0', 'order:item:list', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'order:item:list');

-- order:order:list
SET @perm_parent_33 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 100 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '订单查询', @perm_parent_33, 34, '', '', NULL, 1, 0, 'F', '0', '0', 'order:order:list', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'order:order:list');

-- order:order:query
SET @perm_parent_34 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 100 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '订单详情', @perm_parent_34, 35, '', '', NULL, 1, 0, 'F', '0', '0', 'order:order:query', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'order:order:query');

-- order:order:ship
SET @perm_parent_35 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 100 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '订单发货', @perm_parent_35, 36, '', '', NULL, 1, 0, 'F', '0', '0', 'order:order:ship', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'order:order:ship');

-- purchase:logistics:add
SET @perm_parent_36 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2154 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '采购承运商新增', @perm_parent_36, 37, '', '', NULL, 1, 0, 'F', '0', '0', 'purchase:logistics:add', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'purchase:logistics:add');

-- purchase:logistics:edit
SET @perm_parent_37 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2154 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '采购承运商修改', @perm_parent_37, 38, '', '', NULL, 1, 0, 'F', '0', '0', 'purchase:logistics:edit', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'purchase:logistics:edit');

-- purchase:logistics:list
SET @perm_parent_38 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2154 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '采购承运商查询', @perm_parent_38, 39, '', '', NULL, 1, 0, 'F', '0', '0', 'purchase:logistics:list', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'purchase:logistics:list');

-- purchase:logistics:query
SET @perm_parent_39 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2154 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '采购承运商详情', @perm_parent_39, 40, '', '', NULL, 1, 0, 'F', '0', '0', 'purchase:logistics:query', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'purchase:logistics:query');

-- purchase:logistics:remove
SET @perm_parent_40 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2154 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '采购承运商删除', @perm_parent_40, 41, '', '', NULL, 1, 0, 'F', '0', '0', 'purchase:logistics:remove', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'purchase:logistics:remove');

-- purchase:order:add
SET @perm_parent_41 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2120 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '采购订单新增', @perm_parent_41, 42, '', '', NULL, 1, 0, 'F', '0', '0', 'purchase:order:add', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'purchase:order:add');

-- purchase:order:edit
SET @perm_parent_42 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2120 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '采购订单修改', @perm_parent_42, 43, '', '', NULL, 1, 0, 'F', '0', '0', 'purchase:order:edit', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'purchase:order:edit');

-- purchase:order:list
SET @perm_parent_43 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2120 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '采购订单查询', @perm_parent_43, 44, '', '', NULL, 1, 0, 'F', '0', '0', 'purchase:order:list', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'purchase:order:list');

-- purchase:order:query
SET @perm_parent_44 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2120 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '采购订单详情', @perm_parent_44, 45, '', '', NULL, 1, 0, 'F', '0', '0', 'purchase:order:query', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'purchase:order:query');

-- purchase:ship:instock
SET @perm_parent_45 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2121 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '采购入库生成入库单', @perm_parent_45, 46, '', '', NULL, 1, 0, 'F', '0', '0', 'purchase:ship:instock', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'purchase:ship:instock');

-- purchase:ship:list
SET @perm_parent_46 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2121 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '采购入库查询', @perm_parent_46, 47, '', '', NULL, 1, 0, 'F', '0', '0', 'purchase:ship:list', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'purchase:ship:list');

-- purchase:ship:query
SET @perm_parent_47 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2121 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '采购入库详情', @perm_parent_47, 48, '', '', NULL, 1, 0, 'F', '0', '0', 'purchase:ship:query', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'purchase:ship:query');

-- purchase:ship:receipt
SET @perm_parent_48 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2121 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '采购入库确认收货', @perm_parent_48, 49, '', '', NULL, 1, 0, 'F', '0', '0', 'purchase:ship:receipt', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'purchase:ship:receipt');

-- report:sales:list
SET @perm_parent_49 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 1 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '销售日报查询', @perm_parent_49, 50, '', '', NULL, 1, 0, 'F', '0', '0', 'report:sales:list', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'report:sales:list');

-- shipping:cloud:push
SET @perm_parent_50 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 841 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '云仓发货推送', @perm_parent_50, 51, '', '', NULL, 1, 0, 'F', '0', '0', 'shipping:cloud:push', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'shipping:cloud:push');

-- shipping:ewaybill:cancel
SET @perm_parent_51 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 894 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '平台电子面单cancel', @perm_parent_51, 52, '', '', NULL, 1, 0, 'F', '0', '0', 'shipping:ewaybill:cancel', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'shipping:ewaybill:cancel');

-- shipping:ewaybill:print
SET @perm_parent_52 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 894 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '平台电子面单打印面单', @perm_parent_52, 53, '', '', NULL, 1, 0, 'F', '0', '0', 'shipping:ewaybill:print', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'shipping:ewaybill:print');

-- shipping:ewaybill:ship
SET @perm_parent_53 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 894 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '平台电子面单发货', @perm_parent_53, 54, '', '', NULL, 1, 0, 'F', '0', '0', 'shipping:ewaybill:ship', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'shipping:ewaybill:ship');

-- shipping:favorite:edit
SET @perm_parent_54 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 888 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '常用快递修改', @perm_parent_54, 55, '', '', NULL, 1, 0, 'F', '0', '0', 'shipping:favorite:edit', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'shipping:favorite:edit');

-- shipping:record:list
SET @perm_parent_55 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 889 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '发货记录查询', @perm_parent_55, 56, '', '', NULL, 1, 0, 'F', '0', '0', 'shipping:record:list', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'shipping:record:list');

-- shipping:supplier:confirm
SET @perm_parent_56 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 840 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '供应商发货确认', @perm_parent_56, 57, '', '', NULL, 1, 0, 'F', '0', '0', 'shipping:supplier:confirm', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'shipping:supplier:confirm');

-- shipping:supplier:push
SET @perm_parent_57 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 840 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '供应商发货推送', @perm_parent_57, 58, '', '', NULL, 1, 0, 'F', '0', '0', 'shipping:supplier:push', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'shipping:supplier:push');

-- shipping:trace:query
SET @perm_parent_58 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 888 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '物流轨迹详情', @perm_parent_58, 59, '', '', NULL, 1, 0, 'F', '0', '0', 'shipping:trace:query', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'shipping:trace:query');

-- shop:goods:add
SET @perm_parent_59 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 476 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '店铺商品新增', @perm_parent_59, 60, '', '', NULL, 1, 0, 'F', '0', '0', 'shop:goods:add', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'shop:goods:add');

-- shop:goods:edit
SET @perm_parent_60 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 476 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '店铺商品修改', @perm_parent_60, 61, '', '', NULL, 1, 0, 'F', '0', '0', 'shop:goods:edit', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'shop:goods:edit');

-- shop:goods:link
SET @perm_parent_61 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 476 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '店铺商品关联ERP', @perm_parent_61, 62, '', '', NULL, 1, 0, 'F', '0', '0', 'shop:goods:link', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'shop:goods:link');

-- shop:goods:list
SET @perm_parent_62 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 476 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '店铺商品查询', @perm_parent_62, 63, '', '', NULL, 1, 0, 'F', '0', '0', 'shop:goods:list', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'shop:goods:list');

-- shop:goods:pull
SET @perm_parent_63 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 476 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '店铺商品拉取', @perm_parent_63, 64, '', '', NULL, 1, 0, 'F', '0', '0', 'shop:goods:pull', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'shop:goods:pull');

-- shop:goods:query
SET @perm_parent_64 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 476 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '店铺商品详情', @perm_parent_64, 65, '', '', NULL, 1, 0, 'F', '0', '0', 'shop:goods:query', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'shop:goods:query');

-- shop:goods:remove
SET @perm_parent_65 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 476 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '店铺商品删除', @perm_parent_65, 66, '', '', NULL, 1, 0, 'F', '0', '0', 'shop:goods:remove', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'shop:goods:remove');

-- shop:member:add
SET @perm_parent_66 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 3 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '店铺会员新增', @perm_parent_66, 67, '', '', NULL, 1, 0, 'F', '0', '0', 'shop:member:add', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'shop:member:add');

-- shop:member:edit
SET @perm_parent_67 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 3 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '店铺会员修改', @perm_parent_67, 68, '', '', NULL, 1, 0, 'F', '0', '0', 'shop:member:edit', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'shop:member:edit');

-- shop:member:list
SET @perm_parent_68 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 3 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '店铺会员查询', @perm_parent_68, 69, '', '', NULL, 1, 0, 'F', '0', '0', 'shop:member:list', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'shop:member:list');

-- shop:member:query
SET @perm_parent_69 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 3 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '店铺会员详情', @perm_parent_69, 70, '', '', NULL, 1, 0, 'F', '0', '0', 'shop:member:query', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'shop:member:query');

-- shop:merchant:add
SET @perm_parent_70 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 336 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '商户新增', @perm_parent_70, 71, '', '', NULL, 1, 0, 'F', '0', '0', 'shop:merchant:add', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'shop:merchant:add');

-- shop:merchant:edit
SET @perm_parent_71 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 336 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '商户修改', @perm_parent_71, 72, '', '', NULL, 1, 0, 'F', '0', '0', 'shop:merchant:edit', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'shop:merchant:edit');

-- shop:merchant:list
SET @perm_parent_72 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 336 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '商户查询', @perm_parent_72, 73, '', '', NULL, 1, 0, 'F', '0', '0', 'shop:merchant:list', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'shop:merchant:list');

-- shop:merchant:query
SET @perm_parent_73 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 336 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '商户详情', @perm_parent_73, 74, '', '', NULL, 1, 0, 'F', '0', '0', 'shop:merchant:query', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'shop:merchant:query');

-- shop:merchant:remove
SET @perm_parent_74 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 336 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '商户删除', @perm_parent_74, 75, '', '', NULL, 1, 0, 'F', '0', '0', 'shop:merchant:remove', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'shop:merchant:remove');

-- shop:order:add
SET @perm_parent_75 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 102 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '店铺订单新增', @perm_parent_75, 76, '', '', NULL, 1, 0, 'F', '0', '0', 'shop:order:add', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'shop:order:add');

-- shop:order:list
SET @perm_parent_76 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 102 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '店铺订单查询', @perm_parent_76, 77, '', '', NULL, 1, 0, 'F', '0', '0', 'shop:order:list', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'shop:order:list');

-- shop:order:pull
SET @perm_parent_77 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 102 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '店铺订单拉取', @perm_parent_77, 78, '', '', NULL, 1, 0, 'F', '0', '0', 'shop:order:pull', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'shop:order:pull');

-- shop:order:push
SET @perm_parent_78 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 102 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '店铺订单推送', @perm_parent_78, 79, '', '', NULL, 1, 0, 'F', '0', '0', 'shop:order:push', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'shop:order:push');

-- shop:platform:edit
SET @perm_parent_79 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 1110 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '电商平台配置修改', @perm_parent_79, 80, '', '', NULL, 1, 0, 'F', '0', '0', 'shop:platform:edit', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'shop:platform:edit');

-- shop:platform:list
SET @perm_parent_80 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 1110 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '电商平台配置查询', @perm_parent_80, 81, '', '', NULL, 1, 0, 'F', '0', '0', 'shop:platform:list', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'shop:platform:list');

-- shop:pull:logs
SET @perm_parent_81 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 1101 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '平台拉取日志查看日志', @perm_parent_81, 82, '', '', NULL, 1, 0, 'F', '0', '0', 'shop:pull:logs', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'shop:pull:logs');

-- shop:refund:add
SET @perm_parent_82 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 206 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '店铺售后新增', @perm_parent_82, 83, '', '', NULL, 1, 0, 'F', '0', '0', 'shop:refund:add', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'shop:refund:add');

-- shop:refund:list
SET @perm_parent_83 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 206 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '店铺售后查询', @perm_parent_83, 84, '', '', NULL, 1, 0, 'F', '0', '0', 'shop:refund:list', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'shop:refund:list');

-- shop:refund:pull
SET @perm_parent_84 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 206 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '店铺售后拉取', @perm_parent_84, 85, '', '', NULL, 1, 0, 'F', '0', '0', 'shop:refund:pull', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'shop:refund:pull');

-- shop:refund:push
SET @perm_parent_85 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 206 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '店铺售后推送', @perm_parent_85, 86, '', '', NULL, 1, 0, 'F', '0', '0', 'shop:refund:push', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'shop:refund:push');

-- shop:shop:add
SET @perm_parent_86 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 308 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '店铺新增', @perm_parent_86, 87, '', '', NULL, 1, 0, 'F', '0', '0', 'shop:shop:add', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'shop:shop:add');

-- shop:shop:edit
SET @perm_parent_87 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 308 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '店铺修改', @perm_parent_87, 88, '', '', NULL, 1, 0, 'F', '0', '0', 'shop:shop:edit', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'shop:shop:edit');

-- shop:shop:list
SET @perm_parent_88 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 308 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '店铺查询', @perm_parent_88, 89, '', '', NULL, 1, 0, 'F', '0', '0', 'shop:shop:list', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'shop:shop:list');

-- shop:shop:query
SET @perm_parent_89 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 308 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '店铺详情', @perm_parent_89, 90, '', '', NULL, 1, 0, 'F', '0', '0', 'shop:shop:query', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'shop:shop:query');

-- shop:shop:remove
SET @perm_parent_90 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 308 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '店铺删除', @perm_parent_90, 1, '', '', NULL, 1, 0, 'F', '0', '0', 'shop:shop:remove', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'shop:shop:remove');

-- supplier:goods:add
SET @perm_parent_91 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2172 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '供应商商品新增', @perm_parent_91, 2, '', '', NULL, 1, 0, 'F', '0', '0', 'supplier:goods:add', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'supplier:goods:add');

-- supplier:goods:edit
SET @perm_parent_92 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2172 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '供应商商品修改', @perm_parent_92, 3, '', '', NULL, 1, 0, 'F', '0', '0', 'supplier:goods:edit', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'supplier:goods:edit');

-- supplier:goods:list
SET @perm_parent_93 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2172 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '供应商商品查询', @perm_parent_93, 4, '', '', NULL, 1, 0, 'F', '0', '0', 'supplier:goods:list', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'supplier:goods:list');

-- supplier:goods:query
SET @perm_parent_94 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2172 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '供应商商品详情', @perm_parent_94, 5, '', '', NULL, 1, 0, 'F', '0', '0', 'supplier:goods:query', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'supplier:goods:query');

-- supplier:goods:remove
SET @perm_parent_95 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2172 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '供应商商品删除', @perm_parent_95, 6, '', '', NULL, 1, 0, 'F', '0', '0', 'supplier:goods:remove', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'supplier:goods:remove');

-- supplier:info:add
SET @perm_parent_96 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2108 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '供应商档案新增', @perm_parent_96, 7, '', '', NULL, 1, 0, 'F', '0', '0', 'supplier:info:add', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'supplier:info:add');

-- supplier:info:edit
SET @perm_parent_97 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2108 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '供应商档案修改', @perm_parent_97, 8, '', '', NULL, 1, 0, 'F', '0', '0', 'supplier:info:edit', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'supplier:info:edit');

-- supplier:info:list
SET @perm_parent_98 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2108 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '供应商档案查询', @perm_parent_98, 9, '', '', NULL, 1, 0, 'F', '0', '0', 'supplier:info:list', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'supplier:info:list');

-- supplier:info:query
SET @perm_parent_99 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2108 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '供应商档案详情', @perm_parent_99, 10, '', '', NULL, 1, 0, 'F', '0', '0', 'supplier:info:query', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'supplier:info:query');

-- supplier:info:remove
SET @perm_parent_100 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2108 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '供应商档案删除', @perm_parent_100, 11, '', '', NULL, 1, 0, 'F', '0', '0', 'supplier:info:remove', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'supplier:info:remove');

-- supplier:price:add
SET @perm_parent_101 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2161 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '供应商报价新增', @perm_parent_101, 12, '', '', NULL, 1, 0, 'F', '0', '0', 'supplier:price:add', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'supplier:price:add');

-- supplier:price:edit
SET @perm_parent_102 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2161 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '供应商报价修改', @perm_parent_102, 13, '', '', NULL, 1, 0, 'F', '0', '0', 'supplier:price:edit', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'supplier:price:edit');

-- supplier:price:list
SET @perm_parent_103 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2161 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '供应商报价查询', @perm_parent_103, 14, '', '', NULL, 1, 0, 'F', '0', '0', 'supplier:price:list', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'supplier:price:list');

-- supplier:price:query
SET @perm_parent_104 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2161 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '供应商报价详情', @perm_parent_104, 15, '', '', NULL, 1, 0, 'F', '0', '0', 'supplier:price:query', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'supplier:price:query');

-- supplier:price:remove
SET @perm_parent_105 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2161 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '供应商报价删除', @perm_parent_105, 16, '', '', NULL, 1, 0, 'F', '0', '0', 'supplier:price:remove', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'supplier:price:remove');

-- system:alertChannel:add
SET @perm_parent_106 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2180 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '通知渠道新增', @perm_parent_106, 17, '', '', NULL, 1, 0, 'F', '0', '0', 'system:alertChannel:add', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'system:alertChannel:add');

-- system:alertChannel:edit
SET @perm_parent_107 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2180 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '通知渠道修改', @perm_parent_107, 18, '', '', NULL, 1, 0, 'F', '0', '0', 'system:alertChannel:edit', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'system:alertChannel:edit');

-- system:alertChannel:list
SET @perm_parent_108 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2180 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '通知渠道查询', @perm_parent_108, 19, '', '', NULL, 1, 0, 'F', '0', '0', 'system:alertChannel:list', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'system:alertChannel:list');

-- system:alertChannel:query
SET @perm_parent_109 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2180 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '通知渠道详情', @perm_parent_109, 20, '', '', NULL, 1, 0, 'F', '0', '0', 'system:alertChannel:query', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'system:alertChannel:query');

-- system:alertChannel:remove
SET @perm_parent_110 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2180 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '通知渠道删除', @perm_parent_110, 21, '', '', NULL, 1, 0, 'F', '0', '0', 'system:alertChannel:remove', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'system:alertChannel:remove');

-- system:alertChannel:test
SET @perm_parent_111 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2180 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '通知渠道发送测试', @perm_parent_111, 22, '', '', NULL, 1, 0, 'F', '0', '0', 'system:alertChannel:test', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'system:alertChannel:test');

-- system:dept:add
SET @perm_parent_112 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 5 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '部门新增', @perm_parent_112, 23, '', '', NULL, 1, 0, 'F', '0', '0', 'system:dept:add', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'system:dept:add');

-- system:dept:edit
SET @perm_parent_113 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 5 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '部门修改', @perm_parent_113, 24, '', '', NULL, 1, 0, 'F', '0', '0', 'system:dept:edit', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'system:dept:edit');

-- system:dept:list
SET @perm_parent_114 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 5 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '部门查询', @perm_parent_114, 25, '', '', NULL, 1, 0, 'F', '0', '0', 'system:dept:list', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'system:dept:list');

-- system:dept:query
SET @perm_parent_115 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 5 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '部门详情', @perm_parent_115, 26, '', '', NULL, 1, 0, 'F', '0', '0', 'system:dept:query', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'system:dept:query');

-- system:dept:remove
SET @perm_parent_116 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 5 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '部门删除', @perm_parent_116, 27, '', '', NULL, 1, 0, 'F', '0', '0', 'system:dept:remove', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'system:dept:remove');

-- system:dict:add
SET @perm_parent_117 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 579 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '字典新增', @perm_parent_117, 28, '', '', NULL, 1, 0, 'F', '0', '0', 'system:dict:add', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'system:dict:add');

-- system:dict:edit
SET @perm_parent_118 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 579 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '字典修改', @perm_parent_118, 29, '', '', NULL, 1, 0, 'F', '0', '0', 'system:dict:edit', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'system:dict:edit');

-- system:dict:list
SET @perm_parent_119 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 579 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '字典查询', @perm_parent_119, 30, '', '', NULL, 1, 0, 'F', '0', '0', 'system:dict:list', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'system:dict:list');

-- system:dict:query
SET @perm_parent_120 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 579 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '字典详情', @perm_parent_120, 31, '', '', NULL, 1, 0, 'F', '0', '0', 'system:dict:query', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'system:dict:query');

-- system:dict:remove
SET @perm_parent_121 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 579 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '字典删除', @perm_parent_121, 32, '', '', NULL, 1, 0, 'F', '0', '0', 'system:dict:remove', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'system:dict:remove');

-- system:menu:add
SET @perm_parent_122 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 517 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '菜单新增', @perm_parent_122, 33, '', '', NULL, 1, 0, 'F', '0', '0', 'system:menu:add', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'system:menu:add');

-- system:menu:edit
SET @perm_parent_123 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 517 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '菜单修改', @perm_parent_123, 34, '', '', NULL, 1, 0, 'F', '0', '0', 'system:menu:edit', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'system:menu:edit');

-- system:menu:list
SET @perm_parent_124 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 517 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '菜单查询', @perm_parent_124, 35, '', '', NULL, 1, 0, 'F', '0', '0', 'system:menu:list', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'system:menu:list');

-- system:menu:query
SET @perm_parent_125 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 517 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '菜单详情', @perm_parent_125, 36, '', '', NULL, 1, 0, 'F', '0', '0', 'system:menu:query', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'system:menu:query');

-- system:menu:remove
SET @perm_parent_126 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 517 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '菜单删除', @perm_parent_126, 37, '', '', NULL, 1, 0, 'F', '0', '0', 'system:menu:remove', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'system:menu:remove');

-- system:message:retry
SET @perm_parent_127 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2180 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '消息通知重推通知', @perm_parent_127, 38, '', '', NULL, 1, 0, 'F', '0', '0', 'system:message:retry', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'system:message:retry');

-- system:openAuth:add
SET @perm_parent_128 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2137 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '接口授权新增', @perm_parent_128, 39, '', '', NULL, 1, 0, 'F', '0', '0', 'system:openAuth:add', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'system:openAuth:add');

-- system:openAuth:edit
SET @perm_parent_129 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2137 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '接口授权修改', @perm_parent_129, 40, '', '', NULL, 1, 0, 'F', '0', '0', 'system:openAuth:edit', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'system:openAuth:edit');

-- system:openAuth:list
SET @perm_parent_130 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2137 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '接口授权查询', @perm_parent_130, 41, '', '', NULL, 1, 0, 'F', '0', '0', 'system:openAuth:list', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'system:openAuth:list');

-- system:openAuth:query
SET @perm_parent_131 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2137 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '接口授权详情', @perm_parent_131, 42, '', '', NULL, 1, 0, 'F', '0', '0', 'system:openAuth:query', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'system:openAuth:query');

-- system:openAuth:remove
SET @perm_parent_132 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2137 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '接口授权删除', @perm_parent_132, 43, '', '', NULL, 1, 0, 'F', '0', '0', 'system:openAuth:remove', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'system:openAuth:remove');

-- system:role:add
SET @perm_parent_133 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2090 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '角色新增', @perm_parent_133, 44, '', '', NULL, 1, 0, 'F', '0', '0', 'system:role:add', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'system:role:add');

-- system:role:edit
SET @perm_parent_134 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2090 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '角色修改', @perm_parent_134, 45, '', '', NULL, 1, 0, 'F', '0', '0', 'system:role:edit', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'system:role:edit');

-- system:role:list
SET @perm_parent_135 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2090 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '角色查询', @perm_parent_135, 46, '', '', NULL, 1, 0, 'F', '0', '0', 'system:role:list', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'system:role:list');

-- system:role:query
SET @perm_parent_136 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2090 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '角色详情', @perm_parent_136, 47, '', '', NULL, 1, 0, 'F', '0', '0', 'system:role:query', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'system:role:query');

-- system:role:remove
SET @perm_parent_137 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2090 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '角色删除', @perm_parent_137, 48, '', '', NULL, 1, 0, 'F', '0', '0', 'system:role:remove', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'system:role:remove');

-- system:task:edit
SET @perm_parent_138 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 1186 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '定时任务修改', @perm_parent_138, 49, '', '', NULL, 1, 0, 'F', '0', '0', 'system:task:edit', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'system:task:edit');

-- system:task:list
SET @perm_parent_139 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 1186 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '定时任务查询', @perm_parent_139, 50, '', '', NULL, 1, 0, 'F', '0', '0', 'system:task:list', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'system:task:list');

-- system:task:query
SET @perm_parent_140 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 1186 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '定时任务详情', @perm_parent_140, 51, '', '', NULL, 1, 0, 'F', '0', '0', 'system:task:query', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'system:task:query');

-- system:user:add
SET @perm_parent_141 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 516 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '用户新增', @perm_parent_141, 52, '', '', NULL, 1, 0, 'F', '0', '0', 'system:user:add', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'system:user:add');

-- system:user:edit
SET @perm_parent_142 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 516 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '用户修改', @perm_parent_142, 53, '', '', NULL, 1, 0, 'F', '0', '0', 'system:user:edit', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'system:user:edit');

-- system:user:list
SET @perm_parent_143 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 516 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '用户查询', @perm_parent_143, 54, '', '', NULL, 1, 0, 'F', '0', '0', 'system:user:list', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'system:user:list');

-- system:user:query
SET @perm_parent_144 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 516 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '用户详情', @perm_parent_144, 55, '', '', NULL, 1, 0, 'F', '0', '0', 'system:user:query', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'system:user:query');

-- system:user:remove
SET @perm_parent_145 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 516 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '用户删除', @perm_parent_145, 56, '', '', NULL, 1, 0, 'F', '0', '0', 'system:user:remove', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'system:user:remove');

-- system:user:resetPwd
SET @perm_parent_146 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 516 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '用户重置密码', @perm_parent_146, 57, '', '', NULL, 1, 0, 'F', '0', '0', 'system:user:resetPwd', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'system:user:resetPwd');

-- vendor:stock:edit
SET @perm_parent_147 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2191 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '供应商库存修改', @perm_parent_147, 58, '', '', NULL, 1, 0, 'F', '0', '0', 'vendor:stock:edit', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'vendor:stock:edit');

-- vendor:stock:list
SET @perm_parent_148 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2191 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '供应商库存查询', @perm_parent_148, 59, '', '', NULL, 1, 0, 'F', '0', '0', 'vendor:stock:list', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'vendor:stock:list');

-- vendor:stock:query
SET @perm_parent_149 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2191 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '供应商库存详情', @perm_parent_149, 60, '', '', NULL, 1, 0, 'F', '0', '0', 'vendor:stock:query', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'vendor:stock:query');

-- vendor:supply:confirm
SET @perm_parent_150 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2190 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '供应商供货单确认', @perm_parent_150, 61, '', '', NULL, 1, 0, 'F', '0', '0', 'vendor:supply:confirm', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'vendor:supply:confirm');

-- vendor:supply:list
SET @perm_parent_151 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2190 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '供应商供货单查询', @perm_parent_151, 62, '', '', NULL, 1, 0, 'F', '0', '0', 'vendor:supply:list', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'vendor:supply:list');

-- vendor:supply:query
SET @perm_parent_152 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2190 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '供应商供货单详情', @perm_parent_152, 63, '', '', NULL, 1, 0, 'F', '0', '0', 'vendor:supply:query', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'vendor:supply:query');

-- waybill:account:edit
SET @perm_parent_153 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 884 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '电子面单账户修改', @perm_parent_153, 64, '', '', NULL, 1, 0, 'F', '0', '0', 'waybill:account:edit', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'waybill:account:edit');

-- waybill:account:list
SET @perm_parent_154 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 884 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '电子面单账户查询', @perm_parent_154, 65, '', '', NULL, 1, 0, 'F', '0', '0', 'waybill:account:list', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'waybill:account:list');

-- waybill:account:pull
SET @perm_parent_155 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 884 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '电子面单账户拉取', @perm_parent_155, 66, '', '', NULL, 1, 0, 'F', '0', '0', 'waybill:account:pull', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'waybill:account:pull');

-- waybill:account:share
SET @perm_parent_156 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 884 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '电子面单账户共享面单', @perm_parent_156, 67, '', '', NULL, 1, 0, 'F', '0', '0', 'waybill:account:share', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'waybill:account:share');

-- wms:position:add
SET @perm_parent_157 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2117 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '仓位新增', @perm_parent_157, 68, '', '', NULL, 1, 0, 'F', '0', '0', 'wms:position:add', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'wms:position:add');

-- wms:position:edit
SET @perm_parent_158 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2117 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '仓位修改', @perm_parent_158, 69, '', '', NULL, 1, 0, 'F', '0', '0', 'wms:position:edit', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'wms:position:edit');

-- wms:position:list
SET @perm_parent_159 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2117 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '仓位查询', @perm_parent_159, 70, '', '', NULL, 1, 0, 'F', '0', '0', 'wms:position:list', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'wms:position:list');

-- wms:position:query
SET @perm_parent_160 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2117 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '仓位详情', @perm_parent_160, 71, '', '', NULL, 1, 0, 'F', '0', '0', 'wms:position:query', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'wms:position:query');

-- wms:position:remove
SET @perm_parent_161 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2117 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '仓位删除', @perm_parent_161, 72, '', '', NULL, 1, 0, 'F', '0', '0', 'wms:position:remove', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'wms:position:remove');

-- wms:stockIn:add
SET @perm_parent_162 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 906 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '入库单新增', @perm_parent_162, 73, '', '', NULL, 1, 0, 'F', '0', '0', 'wms:stockIn:add', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'wms:stockIn:add');

-- wms:stockIn:in
SET @perm_parent_163 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 906 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '入库单执行入库', @perm_parent_163, 74, '', '', NULL, 1, 0, 'F', '0', '0', 'wms:stockIn:in', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'wms:stockIn:in');

-- wms:stockIn:list
SET @perm_parent_164 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 906 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '入库单查询', @perm_parent_164, 75, '', '', NULL, 1, 0, 'F', '0', '0', 'wms:stockIn:list', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'wms:stockIn:list');

-- wms:stockIn:query
SET @perm_parent_165 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 906 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '入库单详情', @perm_parent_165, 76, '', '', NULL, 1, 0, 'F', '0', '0', 'wms:stockIn:query', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'wms:stockIn:query');

-- wms:stockOut:add
SET @perm_parent_166 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 916 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '出库单新增', @perm_parent_166, 77, '', '', NULL, 1, 0, 'F', '0', '0', 'wms:stockOut:add', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'wms:stockOut:add');

-- wms:stockOut:list
SET @perm_parent_167 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 916 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '出库单查询', @perm_parent_167, 78, '', '', NULL, 1, 0, 'F', '0', '0', 'wms:stockOut:list', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'wms:stockOut:list');

-- wms:stockOut:out
SET @perm_parent_168 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 916 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '出库单执行出库', @perm_parent_168, 79, '', '', NULL, 1, 0, 'F', '0', '0', 'wms:stockOut:out', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'wms:stockOut:out');

-- wms:stockOut:print
SET @perm_parent_169 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 916 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '出库单打印面单', @perm_parent_169, 80, '', '', NULL, 1, 0, 'F', '0', '0', 'wms:stockOut:print', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'wms:stockOut:print');

-- wms:stockOut:query
SET @perm_parent_170 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 916 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '出库单详情', @perm_parent_170, 81, '', '', NULL, 1, 0, 'F', '0', '0', 'wms:stockOut:query', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'wms:stockOut:query');

-- wms:stocking:list
SET @perm_parent_171 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2096 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '订单备货查询', @perm_parent_171, 82, '', '', NULL, 1, 0, 'F', '0', '0', 'wms:stocking:list', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'wms:stocking:list');

-- wms:stocking:out
SET @perm_parent_172 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2096 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '订单备货执行出库', @perm_parent_172, 83, '', '', NULL, 1, 0, 'F', '0', '0', 'wms:stocking:out', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'wms:stocking:out');

-- wms:warehouse:add
SET @perm_parent_173 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2114 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '仓库新增', @perm_parent_173, 84, '', '', NULL, 1, 0, 'F', '0', '0', 'wms:warehouse:add', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'wms:warehouse:add');

-- wms:warehouse:edit
SET @perm_parent_174 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2114 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '仓库修改', @perm_parent_174, 85, '', '', NULL, 1, 0, 'F', '0', '0', 'wms:warehouse:edit', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'wms:warehouse:edit');

-- wms:warehouse:list
SET @perm_parent_175 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2114 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '仓库查询', @perm_parent_175, 86, '', '', NULL, 1, 0, 'F', '0', '0', 'wms:warehouse:list', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'wms:warehouse:list');

-- wms:warehouse:query
SET @perm_parent_176 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2114 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '仓库详情', @perm_parent_176, 87, '', '', NULL, 1, 0, 'F', '0', '0', 'wms:warehouse:query', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'wms:warehouse:query');

-- wms:warehouse:remove
SET @perm_parent_177 := COALESCE((SELECT menu_id FROM sys_menu WHERE menu_id = 2114 AND menu_type IN ('M','C') LIMIT 1), 0);
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, query, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark) SELECT '仓库删除', @perm_parent_177, 88, '', '', NULL, 1, 0, 'F', '0', '0', 'wms:warehouse:remove', '#', 'admin', NOW(), '权限节点补全' WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'wms:warehouse:remove');
