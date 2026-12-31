package com.aierp.service.impl;

import com.aierp.model.entity.SysConfig;
import com.aierp.mapper.SysConfigMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;

import com.aierp.service.SysConfigService;

import lombok.AllArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

/**
* @author qilip
* @description 针对表【sys_config(参数配置表)】的数据库操作Service实现
* @createDate 2024-10-23 21:02:48
*/
@AllArgsConstructor
@Service
public class SysConfigServiceImpl extends ServiceImpl<SysConfigMapper, SysConfig>
    implements SysConfigService{
    private final SysConfigMapper configMapper;

    @Override
    public boolean selectCaptchaEnabled() {
        List<SysConfig> sysConfigs = configMapper.selectList(new LambdaQueryWrapper<SysConfig>().eq(SysConfig::getConfigKey, "sys.account.captchaEnabled"));
        // 生产安全默认：未配置参数或配置值为空时默认开启验证码；仅显式配置 "false" 才关闭
        if (sysConfigs == null || sysConfigs.isEmpty()) {
            return true;
        }
        String value = sysConfigs.get(0).getConfigValue();
        return value == null || !"false".equalsIgnoreCase(value.trim());
    }
}




