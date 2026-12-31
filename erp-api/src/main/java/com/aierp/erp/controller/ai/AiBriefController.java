package com.aierp.erp.controller.ai;

import com.aierp.common.AjaxResult;
import com.aierp.erp.serviceImpl.AiBriefService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.security.access.prepost.PreAuthorize;

/**
 * AI工作台简报 - 管理者首页智能看板数据
 */
@Slf4j
@RestController
@RequestMapping("/api/ai")
@RequiredArgsConstructor
public class AiBriefController {

    private final AiBriefService aiBriefService;

    @PreAuthorize("@ss.hasPermi('insight:brief:read')")
    @GetMapping("/brief")
    public AjaxResult getBrief() {
        AiBriefService.AiBriefResponse brief = aiBriefService.generateBrief();
        return AjaxResult.success(brief);
    }
}