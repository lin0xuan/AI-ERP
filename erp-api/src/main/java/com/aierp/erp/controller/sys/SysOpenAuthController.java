package com.aierp.erp.controller.sys;

import com.aierp.common.AjaxResult;
import com.aierp.common.PageQuery;
import com.aierp.common.PageResult;
import com.aierp.common.TableDataInfo;
import com.aierp.model.entity.SysOpenAuth;
import com.aierp.security.common.BaseController;
import com.aierp.service.SysOpenAuthService;
import lombok.AllArgsConstructor;
import org.springframework.beans.BeanUtils;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.*;

import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.StringJoiner;

/**
 * 接口授权（AppKey/AppSecret）管理：密钥列表与详情脱敏，编辑采用字段白名单防越权覆盖 appKey/计数器/审计字段。
 */
@AllArgsConstructor
@RestController
@RequestMapping("/api/sys-api/openAuth")
public class SysOpenAuthController extends BaseController {

    private static final String SECRET_MASK = "******";
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final SysOpenAuthService sysOpenAuthService;

    /**
     * 查询列表（AppSecret 脱敏）
     */
    @PreAuthorize("@ss.hasPermi('system:openAuth:list')")
    @GetMapping("/list")
    public TableDataInfo list(SysOpenAuth bo, PageQuery pageQuery) {
        PageResult<SysOpenAuth> pr = sysOpenAuthService.queryPageList(bo, pageQuery);
        if (pr != null && pr.getRecords() != null) {
            List<SysOpenAuth> masked = new ArrayList<>();
            for (SysOpenAuth row : pr.getRecords()) {
                masked.add(maskSecret(row));
            }
            pr.setRecords(masked);
        }
        return getDataTable(pr);
    }

    /**
     * 获取详细信息（AppSecret 脱敏）
     */
    @PreAuthorize("@ss.hasPermi('system:openAuth:query')")
    @GetMapping(value = "/detail/{id}")
    public AjaxResult getInfo(@PathVariable("id") Long id)
    {
        return success(maskSecret(sysOpenAuthService.getById(id)));
    }

    /**
     * 新增：appKey 唯一；AppSecret 留空时由 SecureRandom 生成；审计字段与计数器由服务端写入。
     */
    @PreAuthorize("@ss.hasPermi('system:openAuth:add')")
    @PostMapping("/add")
    public AjaxResult add(@RequestBody SysOpenAuth bo) {
        if (bo == null || !StringUtils.hasText(bo.getAppKey())) {
            return AjaxResult.error("appKey不能为空");
        }
        SysOpenAuth sysOpenAuth = sysOpenAuthService.queryByAppKey(bo.getAppKey());
        if (sysOpenAuth != null) {
            return AjaxResult.error("appkey已存在");
        }
        SysOpenAuth clean = new SysOpenAuth();
        clean.setAppKey(bo.getAppKey());
        clean.setAppSecret(StringUtils.hasText(bo.getAppSecret()) ? bo.getAppSecret().trim() : generateSecret());
        clean.setWhiteList(normalizeWhiteList(bo.getWhiteList()));
        clean.setStatus(bo.getStatus() != null ? bo.getStatus() : 1);
        clean.setType(bo.getType() != null ? bo.getType() : 20);
        clean.setRemark(bo.getRemark());
        clean.setCreateTime(LocalDateTime.now());
        clean.setCreateBy(getUsername());
        sysOpenAuthService.save(clean);
        return AjaxResult.success("新增成功，请妥善保管 AppSecret", clean);
    }

    /**
     * 修改：仅允许白名单字段，appKey 创建后不可改；传入掩码或留空时保留库中原 AppSecret。
     */
    @PreAuthorize("@ss.hasPermi('system:openAuth:edit')")
    @PutMapping("/edit")
    public AjaxResult edit(@RequestBody SysOpenAuth bo) {
        if (bo == null || bo.getId() == null) return AjaxResult.error("缺少参数：id");

        SysOpenAuth clean = new SysOpenAuth();
        clean.setId(bo.getId());
        if (StringUtils.hasText(bo.getAppSecret()) && !SECRET_MASK.equals(bo.getAppSecret().trim())) {
            clean.setAppSecret(bo.getAppSecret().trim());
        }
        if (bo.getWhiteList() != null) {
            clean.setWhiteList(normalizeWhiteList(bo.getWhiteList()));
        }
        clean.setStatus(bo.getStatus());
        clean.setType(bo.getType());
        clean.setRemark(bo.getRemark());
        clean.setUpdateTime(LocalDateTime.now());
        clean.setUpdateBy(getUsername());
        sysOpenAuthService.updateById(clean);
        return toAjax(1);
    }

    /**
     * 删除
     */
    @PreAuthorize("@ss.hasPermi('system:openAuth:remove')")
    @DeleteMapping("/del/{ids}")
    public AjaxResult remove(@PathVariable Long[] ids) {
        sysOpenAuthService.removeByIds(Arrays.asList(ids));
        return AjaxResult.success();
    }

    private SysOpenAuth maskSecret(SysOpenAuth src) {
        if (src == null) return null;
        SysOpenAuth copy = new SysOpenAuth();
        BeanUtils.copyProperties(src, copy);
        if (StringUtils.hasText(copy.getAppSecret())) {
            copy.setAppSecret(SECRET_MASK);
        }
        return copy;
    }

    private String normalizeWhiteList(String raw) {
        if (raw == null) return null;
        String normalized = raw.replace("\r\n", "\n").replace("\r", "\n");
        StringJoiner joiner = new StringJoiner(",");
        for (String line : normalized.split("\n")) {
            String item = line.trim();
            if (!item.isEmpty()) joiner.add(item);
        }
        return joiner.toString();
    }

    private String generateSecret() {
        byte[] bytes = new byte[24];
        SECURE_RANDOM.nextBytes(bytes);
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format("%02x", b & 0xff));
        }
        return sb.toString();
    }
}
