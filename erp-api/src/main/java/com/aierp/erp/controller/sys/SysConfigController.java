package com.aierp.erp.controller.sys;

import com.aierp.common.AjaxResult;
import com.aierp.enums.HttpStatus;
import com.aierp.model.entity.SysConfig;
import com.aierp.security.PermissionService;
import com.aierp.service.SysConfigService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.AllArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Set;

@AllArgsConstructor
@RestController
@RequestMapping("/api/sys-api/system/config")
public class SysConfigController {
    /** 登录页要读系统名和验证码开关。其余键必须有配置权限。 */
    static final Set<String> PUBLIC_KEYS = Set.of(
            "sys.name", "sys.name.mms", "sys.name.vms", "sys.account.captchaEnabled");

    private final SysConfigService configService;
    private final PermissionService permissionService;

    @GetMapping(value = "/getConfigValue/{key}")
    public AjaxResult getConfigValue(@PathVariable String key)
    {
        if (!canRead(key)) {
            return AjaxResult.error(HttpStatus.FORBIDDEN, "没有权限");
        }
        List<SysConfig> list = configService.list(new LambdaQueryWrapper<SysConfig>().eq(SysConfig::getConfigKey, key));
        if(list!=null && !list.isEmpty())
        {
            return AjaxResult.success(list.get(0));
        }else{
            return AjaxResult.success();
        }
    }

    /**
     * 根据参数键名查询参数值
     * @param configKey 参数键名
     * @return
     */
    @GetMapping(value = "configKey/{configKey}")
    public AjaxResult getConfigByKey(@PathVariable String configKey)
    {
        if (!canRead(configKey)) {
            return AjaxResult.error(HttpStatus.FORBIDDEN, "没有权限");
        }
        List<SysConfig> list = configService.list(new LambdaQueryWrapper<SysConfig>().eq(SysConfig::getConfigKey, configKey));
        if(list!=null && !list.isEmpty())
        {
            return AjaxResult.success(list.get(0));
        }else{
            return AjaxResult.success();
        }
    }

    private boolean canRead(String key) {
        return PUBLIC_KEYS.contains(key) || permissionService.hasPermi("system:config:list");
    }
}
