package com.aierp.erp.insight;

import java.time.Duration;

/**
 * 简报叙事的模型调用抽象：生产环境调用默认大模型，测试以固定桩替代，便于验证降级与数字校验。
 * 未配置模型、超时或调用异常时抛出异常，由 {@link BriefNarrativeService} 统一降级为规则模板。
 */
@FunctionalInterface
public interface NarrativeGenerator {
    Generated generate(String systemPrompt, String userPrompt, Duration timeout) throws Exception;

    record Generated(String text, String model) {}
}