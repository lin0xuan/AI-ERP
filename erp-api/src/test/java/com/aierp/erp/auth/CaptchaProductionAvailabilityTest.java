package com.aierp.erp.auth;

import com.aierp.common.AjaxResult;
import com.aierp.common.config.AiErpConfig;
import com.aierp.common.config.RedisCache;
import com.aierp.erp.controller.sys.CaptchaController;
import com.aierp.service.SysConfigService;
import com.google.code.kaptcha.Producer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.awt.image.BufferedImage;
import java.lang.reflect.Field;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 验证码生产可用性契约（BUG-114）。
 * 线上隔离环境 L3 实测：application.yml 未配置 aierp.captcha-type 时 AiErpConfig.captchaType 为 null，
 * CaptchaController 只匹配 "math"/"char" 导致 image/code 均为 null，先写 Redis 再在 ImageIO.write 抛 "image == null!"，
 * 最终所有开启验证码的登录请求全部失败。
 */
class CaptchaProductionAvailabilityTest {

    private Producer captchaProducer;
    private Producer captchaProducerMath;
    private RedisCache redisCache;
    private SysConfigService configService;
    private CaptchaController controller;
    private String originalType;

    @BeforeEach
    void setUp() {
        originalType = AiErpConfig.getCaptchaType();
        captchaProducer = mock(Producer.class);
        captchaProducerMath = mock(Producer.class);
        redisCache = mock(RedisCache.class);
        configService = mock(SysConfigService.class);
        controller = new CaptchaController();
        injectField(controller, "captchaProducer", captchaProducer);
        injectField(controller, "captchaProducerMath", captchaProducerMath);
        injectField(controller, "redisCache", redisCache);
        injectField(controller, "configService", configService);
        when(configService.selectCaptchaEnabled()).thenReturn(true);
    }

    @AfterEach
    void tearDown() {
        new AiErpConfig().setCaptchaType(originalType);
    }

    private static BufferedImage sampleImage() {
        BufferedImage image = new BufferedImage(120, 40, BufferedImage.TYPE_INT_RGB);
        image.setRGB(1, 1, 0xFF00FF);
        return image;
    }

    @Test
    void captchaTypeNullStillProducesUsableMathCaptcha() {
        new AiErpConfig().setCaptchaType(null);
        when(captchaProducerMath.createText()).thenReturn("7+3=?@10");
        when(captchaProducerMath.createImage("7+3=?")).thenReturn(sampleImage());

        AjaxResult res = assertDoesNotThrow(() -> controller.getCode(),
                "aierp.captcha-type 缺省为 null 时必须回退到 math 成功生成验证码，绝不能抛 image == null");

        assertEquals(200, res.get("code"), "验证码接口必须返回业务成功 code=200");
        assertNotNull(res.get("uuid"), "成功响应必须带 uuid");
        assertNotNull(res.get("img"), "成功响应必须带 base64 图片 img");
        assertTrue(String.valueOf(res.get("img")).length() > 40, "base64 图片内容应非空");

        ArgumentCaptor<Object> valueCaptor = ArgumentCaptor.forClass(Object.class);
        verify(redisCache).setCacheObject(eq("captcha_codes:" + res.get("uuid")), valueCaptor.capture(),
                anyInt(), eq(TimeUnit.MINUTES));
        assertEquals("10", String.valueOf(valueCaptor.getValue()), "写入 Redis 的答案必须与图片题面一致");
    }

    @Test
    void captchaTypeCaseAndWhitespaceNormalizedAndUnknownDefaultsSafely() {
        new AiErpConfig().setCaptchaType(" CHAR ");
        when(captchaProducer.createText()).thenReturn("AbC9");
        when(captchaProducer.createImage("AbC9")).thenReturn(sampleImage());

        AjaxResult charRes = assertDoesNotThrow(() -> controller.getCode(), "大写/带空格 CHAR 类型也应识别");
        assertEquals(200, charRes.get("code"));
        assertNotNull(charRes.get("img"));
        verify(redisCache).setCacheObject(eq("captcha_codes:" + charRes.get("uuid")), eq("AbC9"), anyInt(), eq(TimeUnit.MINUTES));

        clearInvocations(redisCache);
        new AiErpConfig().setCaptchaType("unknown-captcha-kind");
        when(captchaProducerMath.createText()).thenReturn("4+5=?@9");
        when(captchaProducerMath.createImage("4+5=?")).thenReturn(sampleImage());

        AjaxResult fallbackRes = assertDoesNotThrow(() -> controller.getCode(), "未知验证码类型必须安全回退而不是产出 null 图片");
        assertEquals(200, fallbackRes.get("code"));
        assertNotNull(fallbackRes.get("img"));
        verify(redisCache).setCacheObject(eq("captcha_codes:" + fallbackRes.get("uuid")), eq("9"), anyInt(), eq(TimeUnit.MINUTES));
    }

    @Test
    void nullImageFailsCleanlyWithoutWritingBrokenCaptchaToRedis() {
        new AiErpConfig().setCaptchaType("math");
        when(captchaProducerMath.createText()).thenReturn("1+2=?@3");
        when(captchaProducerMath.createImage("1+2=?")).thenReturn(null);

        AjaxResult res = assertDoesNotThrow(() -> controller.getCode(), "图片生成结果为 null 时必须返回明确错误结果而不是裸抛异常");
        assertNotEquals(200, res.get("code"), "图片生成失败不能返回 code=200");
        verify(redisCache, never()).setCacheObject(anyString(), any(), anyInt(), any(TimeUnit.class));
    }

    private static void injectField(Object target, String name, Object value) {
        try {
            Field field = target.getClass().getDeclaredField(name);
            field.setAccessible(true);
            field.set(target, value);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("反射注入字段失败: " + name, e);
        }
    }
}
