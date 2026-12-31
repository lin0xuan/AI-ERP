
-- 登录审计日志表（M-01 登录安全审计）
CREATE TABLE IF NOT EXISTS `sys_logininfor` (
  `info_id` bigint NOT NULL AUTO_INCREMENT COMMENT '访问ID',
  `user_name` varchar(50) DEFAULT NULL COMMENT '登录账号',
  `ipaddr` varchar(128) DEFAULT NULL COMMENT '登录IP地址',
  `status` char(1) DEFAULT '0' COMMENT '登录状态（0成功 1失败）',
  `msg` varchar(255) DEFAULT NULL COMMENT '提示消息',
  `login_time` datetime DEFAULT NULL COMMENT '登录时间',
  PRIMARY KEY (`info_id`) USING BTREE,
  KEY `idx_sys_login_time` (`login_time`) USING BTREE,
  KEY `idx_sys_user_name` (`user_name`) USING BTREE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='系统登录日志';

-- 安全相关系统参数幂等种子（不写入任何角色授权，遵守 FP-04）
INSERT INTO `sys_config` (`config_name`, `config_key`, `config_value`, `config_type`, `create_by`, `remark`)
SELECT '账号自助-验证码开关', 'sys.account.captchaEnabled', 'true', 'Y', 'system', '是否开启验证码功能（true开启，false关闭）'
FROM DUAL WHERE NOT EXISTS (SELECT 1 FROM `sys_config` sc WHERE sc.`config_key` = 'sys.account.captchaEnabled');

UPDATE `sys_config` SET `config_value` = 'true' WHERE `config_key` = 'sys.account.captchaEnabled';

INSERT INTO `sys_config` (`config_name`, `config_key`, `config_value`, `config_type`, `create_by`, `remark`)
SELECT '登录-IP黑名单', 'sys.login.blackIPList', '', 'Y', 'system', '逗号/分号分隔的IP或网段，默认空'
FROM DUAL WHERE NOT EXISTS (SELECT 1 FROM `sys_config` sc WHERE sc.`config_key` = 'sys.login.blackIPList');

INSERT INTO `sys_config` (`config_name`, `config_key`, `config_value`, `config_type`, `create_by`, `remark`)
SELECT '密码-最大重试次数', 'sys.user.password.maxRetryCount', '5', 'Y', 'system', '连续登录失败达到该次数后锁定'
FROM DUAL WHERE NOT EXISTS (SELECT 1 FROM `sys_config` sc WHERE sc.`config_key` = 'sys.user.password.maxRetryCount');

INSERT INTO `sys_config` (`config_name`, `config_key`, `config_value`, `config_type`, `create_by`, `remark`)
SELECT '密码-锁定时长(分钟)', 'sys.user.password.lockTime', '10', 'Y', 'system', '连续失败后锁定时间窗口（分钟）'
FROM DUAL WHERE NOT EXISTS (SELECT 1 FROM `sys_config` sc WHERE sc.`config_key` = 'sys.user.password.lockTime');
