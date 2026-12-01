package com.aierp.erp.controller.ai;

import com.aierp.common.AjaxResult;
import com.aierp.model.entity.AiConfig;
import com.aierp.service.AiConfigService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.List;

@RequiredArgsConstructor
@RestController
@RequestMapping("/api/ai/config")
@PreAuthorize("@ss.hasPermi('ai:config:list')")
public class AiConfigController {

    private final AiConfigService aiConfigService;

    @GetMapping("/list")
    public AjaxResult list() {
        List<AiConfig> list = aiConfigService.list();
        list.forEach(AiConfigController::maskKey);
        return AjaxResult.success(list);
    }

    @GetMapping("/{id}")
    public AjaxResult getById(@PathVariable Long id) {
        AiConfig config = aiConfigService.getById(id);
        maskKey(config);
        return AjaxResult.success(config);
    }

    @PostMapping
    public AjaxResult add(@RequestBody AiConfig config) {
        config.setCreateTime(LocalDateTime.now());
        aiConfigService.save(config);
        return AjaxResult.success();
    }

    @PutMapping
    public AjaxResult edit(@RequestBody AiConfig config) {
        if (config.getId() != null && (config.getApiKey() == null || config.getApiKey().isBlank() || config.getApiKey().contains("****"))) {
            AiConfig existing = aiConfigService.getById(config.getId());
            if (existing != null) {
                config.setApiKey(existing.getApiKey());
            }
        }
        config.setUpdateTime(LocalDateTime.now());
        aiConfigService.updateById(config);
        return AjaxResult.success();
    }

    @DeleteMapping("/{id}")
    public AjaxResult remove(@PathVariable Long id) {
        aiConfigService.removeById(id);
        return AjaxResult.success();
    }

    @PutMapping("/{id}/default")
    public AjaxResult setDefault(@PathVariable Long id) {
        if (!aiConfigService.setDefault(id)) {
            return AjaxResult.error("模型不存在");
        }
        return AjaxResult.success();
    }

    private static void maskKey(AiConfig config) {
        if (config == null || config.getApiKey() == null || config.getApiKey().isBlank()) {
            return;
        }
        String key = config.getApiKey();
        config.setApiKey(key.length() <= 8 ? "****" : key.substring(0, 3) + "****" + key.substring(key.length() - 4));
    }
}
