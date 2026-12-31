package com.aierp.erp.controller.sys;

import com.aierp.common.AjaxResult;
import com.aierp.common.DateHelper;
import com.aierp.common.PageQuery;
import com.aierp.common.PageResult;
import com.aierp.common.TableDataInfo;
import com.aierp.enums.HttpStatus;
import com.aierp.model.entity.SysConfig;
import com.aierp.security.PermissionService;
import com.aierp.security.SecurityWhitelist;
import com.aierp.service.SysConfigService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import lombok.AllArgsConstructor;
import com.aierp.security.annotation.AuthenticatedOnly;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

@AllArgsConstructor
@RestController
@RequestMapping("/api/sys-api/system/config")
public class SysConfigController {
    /** 登录页要读系统名和验证码开关。其余键必须有配置权限。 */
    static final Set<String> PUBLIC_KEYS = SecurityWhitelist.PUBLIC_CONFIG_KEYS;

    private final SysConfigService configService;
    private final PermissionService permissionService;

    @PreAuthorize("@ss.hasPermi('system:config:remove')")
    @PostMapping("/refreshCache")
    public AjaxResult refreshCache() {
        return AjaxResult.success("参数直接读取数据库，无需刷新缓存");
    }

    @PreAuthorize("@ss.hasPermi('system:config:list')")
    @GetMapping("/list")
    public TableDataInfo list(SysConfig config, PageQuery pageQuery) {
        DateHelper.DateRange range = DateHelper.normalizeDateRange(config.getBeginTime(), config.getEndTime());
        LambdaQueryWrapper<SysConfig> query = new LambdaQueryWrapper<SysConfig>()
                .like(StringUtils.hasText(config.getConfigName()), SysConfig::getConfigName, config.getConfigName())
                .like(StringUtils.hasText(config.getConfigKey()), SysConfig::getConfigKey, config.getConfigKey())
                .eq(StringUtils.hasText(config.getConfigType()), SysConfig::getConfigType, config.getConfigType())
                .ge(range.startTime() != null, SysConfig::getCreateTime, range.startTime() + " 00:00:00")
                .le(range.endTime() != null, SysConfig::getCreateTime, range.endTime() + " 23:59:59")
                .orderByDesc(SysConfig::getCreateTime);
        Page<SysConfig> page = configService.page(pageQuery.build(), query);
        TableDataInfo result = new TableDataInfo();
        result.setRows(page.getRecords());
        result.setTotal(page.getTotal());
        result.setCode(HttpStatus.SUCCESS);
        result.setMsg("查询成功");
        return result;
    }

    @PreAuthorize("@ss.hasPermi('system:config:query')")
    @GetMapping("/{configId:\\d+}")
    public AjaxResult getInfo(@PathVariable Integer configId) {
        SysConfig config = configService.getById(configId);
        return config == null ? AjaxResult.error("参数配置不存在") : AjaxResult.success(config);
    }

    @PreAuthorize("@ss.hasPermi('system:config:add')")
    @PostMapping
    public AjaxResult add(@RequestBody SysConfig config) {
        AjaxResult validation = validate(config);
        if (validation != null) return validation;
        if (configKeyExists(config.getConfigKey(), null)) return AjaxResult.error("参数键名已存在");
        config.setConfigId(null);
        config.setCreateTime(LocalDateTime.now());
        config.setUpdateTime(null);
        return configService.save(config) ? AjaxResult.success() : AjaxResult.error("新增参数配置失败");
    }

    @PreAuthorize("@ss.hasPermi('system:config:edit')")
    @PutMapping
    public AjaxResult edit(@RequestBody SysConfig config) {
        if (config.getConfigId() == null) return AjaxResult.error("参数主键不能为空");
        SysConfig existing = configService.getById(config.getConfigId());
        if (existing == null) return AjaxResult.error("参数配置不存在");
        AjaxResult validation = validate(config);
        if (validation != null) return validation;
        if (configKeyExists(config.getConfigKey(), config.getConfigId())) return AjaxResult.error("参数键名已存在");
        config.setCreateBy(existing.getCreateBy());
        config.setCreateTime(existing.getCreateTime());
        config.setUpdateTime(LocalDateTime.now());
        return configService.updateById(config) ? AjaxResult.success() : AjaxResult.error("修改参数配置失败");
    }

    @PreAuthorize("@ss.hasPermi('system:config:remove')")
    @DeleteMapping("/{configIds}")
    public AjaxResult remove(@PathVariable List<Integer> configIds) {
        if (configIds.isEmpty()) return AjaxResult.error("请选择要删除的参数配置");
        List<SysConfig> configs = configService.listByIds(configIds);
        if (configs.stream().anyMatch(c -> "Y".equals(c.getConfigType()))) {
            return AjaxResult.error("系统内置参数不允许删除");
        }
        return configService.removeBatchByIds(configIds) ? AjaxResult.success() : AjaxResult.error("删除参数配置失败");
    }

    private AjaxResult validate(SysConfig config) {
        if (!StringUtils.hasText(config.getConfigName())) return AjaxResult.error("参数名称不能为空");
        if (!StringUtils.hasText(config.getConfigKey())) return AjaxResult.error("参数键名不能为空");
        if (!StringUtils.hasText(config.getConfigValue())) return AjaxResult.error("参数键值不能为空");
        config.setConfigName(config.getConfigName().trim());
        config.setConfigKey(config.getConfigKey().trim());
        if (!"Y".equals(config.getConfigType())) config.setConfigType("N");
        return null;
    }

    private boolean configKeyExists(String configKey, Integer excludeId) {
        return configService.count(new LambdaQueryWrapper<SysConfig>()
                .eq(SysConfig::getConfigKey, configKey)
                .ne(excludeId != null, SysConfig::getConfigId, excludeId)) > 0;
    }

    @AuthenticatedOnly(reason = "公开配置键在 SecurityWhitelist 放行，非公开键由方法内 canRead 校验 system:config:list 权限并抛 403")
    @GetMapping(value = "/getConfigValue/{key}")
    public AjaxResult getConfigValue(@PathVariable String key)
    {
        if (!canRead(key)) {
            throw new AccessDeniedException("无权限读取该参数配置");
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
    @AuthenticatedOnly(reason = "公开配置键在 SecurityWhitelist 放行，非公开键由方法内 canRead 校验 system:config:list 权限并抛 403")
    @GetMapping(value = "configKey/{configKey}")
    public AjaxResult getConfigByKey(@PathVariable String configKey)
    {
        if (!canRead(configKey)) {
            throw new AccessDeniedException("无权限读取该参数配置");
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
        return SecurityWhitelist.isPublicConfigKey(key) || permissionService.hasPermi("system:config:list");
    }
}
