-- 第二阶段：AI 主动经营分析菜单与权限（幂等）。不自动给已有非管理员角色授权；
-- 已拥有 data:center:read / data:center:manage 的角色由后端 InsightAccess 兼容放行。
INSERT INTO sys_menu(menu_name,parent_id,order_num,path,component,is_frame,is_cache,menu_type,visible,status,perms,icon,create_by,create_time)
SELECT 'AI 经营分析',0,86,'/insight','Layout',1,1,'M','0','0','','monitor','admin',NOW()
WHERE NOT EXISTS(SELECT 1 FROM sys_menu WHERE path='/insight');
SET @ins_parent=(SELECT menu_id FROM sys_menu WHERE path='/insight' ORDER BY menu_id LIMIT 1);
INSERT INTO sys_menu(menu_name,parent_id,order_num,path,component,is_frame,is_cache,menu_type,visible,status,perms,icon,create_by,create_time)
SELECT '每日经营简报',@ins_parent,1,'brief','insight/brief',1,1,'C','0','0','insight:brief:read','date','admin',NOW()
WHERE NOT EXISTS(SELECT 1 FROM sys_menu WHERE perms='insight:brief:read');
SET @ins_brief=(SELECT menu_id FROM sys_menu WHERE perms='insight:brief:read' ORDER BY menu_id LIMIT 1);
INSERT INTO sys_menu(menu_name,parent_id,order_num,path,menu_type,visible,status,perms,create_by,create_time)
SELECT '生成简报',@ins_brief,1,'','F','0','0','insight:brief:generate','admin',NOW()
WHERE NOT EXISTS(SELECT 1 FROM sys_menu WHERE perms='insight:brief:generate');
INSERT INTO sys_menu(menu_name,parent_id,order_num,path,component,is_frame,is_cache,menu_type,visible,status,perms,icon,create_by,create_time)
SELECT '决策追踪',@ins_parent,2,'decisions','insight/decisions',1,1,'C','0','0','insight:decision:read','checklist','admin',NOW()
WHERE NOT EXISTS(SELECT 1 FROM sys_menu WHERE perms='insight:decision:read');
SET @ins_decisions=(SELECT menu_id FROM sys_menu WHERE perms='insight:decision:read' ORDER BY menu_id LIMIT 1);
INSERT INTO sys_menu(menu_name,parent_id,order_num,path,menu_type,visible,status,perms,create_by,create_time)
SELECT '采纳与拒绝',@ins_decisions,1,'','F','0','0','insight:decision:manage','admin',NOW()
WHERE NOT EXISTS(SELECT 1 FROM sys_menu WHERE perms='insight:decision:manage');