package com.aierp.erp.insight;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class BriefNarrativeServiceTest {
    InsightFixture fx;
    Map<String, Object> brief;

    @BeforeEach
    void setup() {
        fx = new InsightFixture();
        fx.seedMain();
        brief = fx.briefService.brief(InsightFixture.DAY2, null, null);
        List<Map<String, Object>> attributions = new ArrayList<>();
        for (Object item : (List<?>) brief.get("anomalies")) {
            Map<?, ?> anomaly = (Map<?, ?>) item;
            attributions.add(fx.attribution.attribute(InsightFixture.DAY2, InsightFixture.DAY2, String.valueOf(anomaly.get("type")), null, null));
        }
        brief.put("attributions", attributions);
    }

    @Test
    void aiNarrativeAcceptedWhenEveryNumberTracesBackToInput() {
        AtomicReference<String> seenUserPrompt = new AtomicReference<>();
        NarrativeGenerator generator = (systemPrompt, userPrompt, timeout) -> {
            seenUserPrompt.set(userPrompt);
            return new NarrativeGenerator.Generated(
                    "【经营概览】\n2026-11-21 净销售额 60.00 元，支付金额 100.00 元，成功退款 40.00 元，退款率 40.00%。\n\n"
                            + "【异常与归因】\n净销售额较前一日下降 60.00%，主要受店铺与 SKU 退款变化影响。\n\n"
                            + "【行动建议】\n核查 SKU-A 的退款与补货需求。\n\n"
                            + "【风险与数据质量】\n数据来自已发布快照，不包含利润、成本或毛利。", "fake-model");
        };
        BriefNarrativeService service = new BriefNarrativeService(generator, InsightSettings.defaults());
        BriefNarrativeService.Narrative narrative = service.narrate(brief);

        assertEquals(BriefNarrativeService.MODE_AI, narrative.adviceMode());
        assertEquals(BriefNarrativeService.STATUS_SUCCESS, narrative.status());
        assertEquals("fake-model", narrative.model());
        assertNull(narrative.fallbackReason());
        assertTrue(narrative.text().startsWith("【经营概览】"));
        String prompt = seenUserPrompt.get();
        assertTrue(prompt.contains("净销售额 60.00 元"), prompt);
        assertTrue(prompt.contains("SKU-A"), prompt);
        assertTrue(prompt.contains("归因") && prompt.contains("主要驱动"), prompt);
        assertTrue(prompt.contains("建议补货 7 件"), prompt);
        assertTrue(prompt.contains("仅可引用以下数字"), prompt);
    }

    @Test
    void inventedNumberFallsBackToDeterministicTemplate() {
        NarrativeGenerator generator = (systemPrompt, userPrompt, timeout) ->
                new NarrativeGenerator.Generated("【经营概览】\n净销售额 60.00 元，预计利润 99999.00 元。", "fake-model");
        BriefNarrativeService service = new BriefNarrativeService(generator, InsightSettings.defaults());
        BriefNarrativeService.Narrative narrative = service.narrate(brief);

        assertEquals(BriefNarrativeService.MODE_TEMPLATE, narrative.adviceMode());
        assertEquals(BriefNarrativeService.STATUS_FALLBACK, narrative.status());
        assertTrue(narrative.fallbackReason().contains("不可回溯数字"), narrative.fallbackReason());
        assertTrue(narrative.fallbackReason().contains("99999.00"), narrative.fallbackReason());
        assertEquals(BriefNarrativeService.template(brief), narrative.text());
    }

    @Test
    void missingModelTimeoutAndBlankOutputFallBack() {
        BriefNarrativeService unconfigured = new BriefNarrativeService((s, u, t) -> {
            throw new IllegalStateException("未配置默认AI模型");
        }, InsightSettings.defaults());
        var r1 = unconfigured.narrate(brief);
        assertEquals("rule-template", r1.adviceMode());
        assertEquals("FALLBACK", r1.status());
        assertEquals("未配置默认AI模型", r1.fallbackReason());
        assertNull(r1.model());

        BriefNarrativeService timeout = new BriefNarrativeService((s, u, t) -> {
            throw new TimeoutException("timeout");
        }, InsightSettings.defaults());
        assertEquals("AI调用超时", timeout.narrate(brief).fallbackReason());

        BriefNarrativeService blank = new BriefNarrativeService((s, u, t) -> new NarrativeGenerator.Generated("   ", "m"), InsightSettings.defaults());
        assertEquals("AI返回空内容", blank.narrate(brief).fallbackReason());

        BriefNarrativeService failing = new BriefNarrativeService((s, u, t) -> {
            throw new IllegalStateException("socket closed");
        }, InsightSettings.defaults());
        var r4 = failing.narrate(brief);
        assertEquals("FALLBACK", r4.status());
        assertTrue(r4.fallbackReason().startsWith("AI调用失败："), r4.fallbackReason());
    }

    @Test
    void templateIsFactualAndCoversAllFourSections() {
        String template = BriefNarrativeService.template(brief);
        assertTrue(template.contains("【经营概览】"));
        assertTrue(template.contains("【异常与归因】"));
        assertTrue(template.contains("【行动建议】"));
        assertTrue(template.contains("【风险与数据质量】"));
        assertTrue(template.contains("净销售额 60.00 元"), template);
        assertTrue(template.contains("退款率 40.00%"), template);
        assertTrue(template.contains("较前一日"), template);
        assertTrue(template.contains("-60.00%"), template);
        assertTrue(template.contains("归因："), template);
        assertTrue(template.contains("SKU-A"), template);
        assertTrue(template.contains("建议补货 7 件"), template);
        assertTrue(template.contains("SKU-B"), template);
        assertTrue(template.contains("不包含利润、成本或毛利"), template);
    }

    @Test
    void whitelistAllowsPercentDecimalsAndThousandsSeparators() {
        String source = "支付金额 1234.56 元；退款率 40.00%；可售 2.3 天";
        assertTrue(BriefNarrativeService.findUnverifiableNumbers("支付金额 1,234.56 元，退款率 0.4，可售 2.30 天", source).isEmpty());
        assertTrue(BriefNarrativeService.findUnverifiableNumbers("1. 支付金额 1234.56 元\n2. 可售 2.3 天", source).isEmpty());
        List<String> bad = BriefNarrativeService.findUnverifiableNumbers("利润 50 元，退款率 41.00%", source);
        assertEquals(List.of("50", "41.00"), bad);
    }
}