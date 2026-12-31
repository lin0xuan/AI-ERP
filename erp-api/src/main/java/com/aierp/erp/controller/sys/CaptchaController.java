package com.aierp.erp.controller.sys;

import com.aierp.common.AjaxResult;
import com.aierp.common.config.AiErpConfig;
import com.aierp.common.config.RedisCache;
import com.aierp.common.constant.CacheConstants;
import com.aierp.common.constant.Constants;
import com.aierp.common.sign.Base64;
import com.aierp.common.utils.IdUtils;
import com.aierp.service.SysConfigService;
import com.google.code.kaptcha.Producer;
import jakarta.annotation.Resource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.util.FastByteArrayOutputStream;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.concurrent.TimeUnit;

/**
 * 验证码操作处理
 * 
 * @author qihang
 */
@RestController
public class CaptchaController
{
    @Resource(name = "captchaProducer")
//    @Qualifier("captchaProducer")
    private Producer captchaProducer;

    @Resource(name = "captchaProducerMath")
//@Qualifier("captchaProducerMath")
    private Producer captchaProducerMath;

    @Autowired
    private RedisCache redisCache;
    
    @Autowired
    private SysConfigService configService;

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(CaptchaController.class);
    /**
     * 生成验证码
     */
    @GetMapping("/api/sys-api/captchaImage")
    public AjaxResult getCode() throws IOException
    {
        AjaxResult ajax = AjaxResult.success();
        boolean captchaEnabled = configService.selectCaptchaEnabled();
        ajax.put("captchaEnabled", captchaEnabled);
        if (!captchaEnabled)
        {
            return ajax;
        }

        // 保存验证码信息
        String uuid = IdUtils.simpleUUID();
        String verifyKey = CacheConstants.CAPTCHA_CODE_KEY + uuid;

        String capStr = null, code = null;
        BufferedImage image = null;
        // 生成验证码：缺省(null)、大小写/空白差异及未知类型均安全回退 math，避免全新部署因未配置 aierp.captcha-type 无法登录
        String rawType = AiErpConfig.getCaptchaType();
        String captchaType = rawType == null ? "math" : rawType.trim().toLowerCase(java.util.Locale.ROOT);
        if ("char".equals(captchaType))
        {
            capStr = code = captchaProducer.createText();
            if (capStr != null && !capStr.isEmpty())
            {
                image = captchaProducer.createImage(capStr);
            }
        }
        else
        {
            String capText = captchaProducerMath.createText();
            int at = capText == null ? -1 : capText.lastIndexOf("@");
            if (at >= 0)
            {
                capStr = capText.substring(0, at);
                code = capText.substring(at + 1);
            }
            else
            {
                capStr = capText;
                code = capText;
            }
            if (capStr != null && !capStr.isEmpty())
            {
                image = captchaProducerMath.createImage(capStr);
            }
        }

        // 必须先成功编码出非空图片再写 Redis，避免验证码生成失败时在缓存中残留无法登录的脏键
        if (image == null || code == null)
        {
            log.error("生成验证码失败：图片或答案为空, captchaType={}", captchaType);
            return AjaxResult.error("验证码图片生成失败，请稍后重试");
        }
        FastByteArrayOutputStream os = new FastByteArrayOutputStream();
        try
        {
            if (!ImageIO.write(image, "jpg", os) || os.size() <= 0)
            {
                log.error("生成验证码失败：ImageIO 未输出有效 JPEG 数据");
                return AjaxResult.error("验证码图片生成失败，请稍后重试");
            }
        }
        catch (Exception e)
        {
            log.error("生成验证码图片失败: {}", e.toString());
            return AjaxResult.error("验证码图片生成失败，请稍后重试");
        }

        redisCache.setCacheObject(verifyKey, code, Constants.CAPTCHA_EXPIRATION, TimeUnit.MINUTES);
        ajax.put("uuid", uuid);
        ajax.put("img", Base64.encode(os.toByteArray()));
        return ajax;
    }
}
