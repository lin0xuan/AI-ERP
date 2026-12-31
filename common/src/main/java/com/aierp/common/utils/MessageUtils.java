package com.aierp.common.utils;

import com.aierp.common.utils.SpringUtils;
import org.springframework.context.MessageSource;
import org.springframework.context.NoSuchMessageException;
import org.springframework.context.i18n.LocaleContextHolder;

import java.text.MessageFormat;
import java.util.Locale;
import java.util.ResourceBundle;

/**
 * 获取 i18n 资源文件。
 * 解析顺序：Spring MessageSource（若容器就绪） -> classpath messages.properties ResourceBundle -> defaultMessage。
 * 任何情况下都不会因为缺少容器 Bean 或资源键而向调用方抛出异常或把原始 key 当成翻译文案返回。
 */
public class MessageUtils
{
    private static final String BUNDLE_BASENAME = "messages";

    /**
     * 根据消息键和参数获取国际化消息；找不到时返回 null（便于 BaseException 回退 defaultMessage）。
     */
    public static String message(String code, Object... args)
    {
        return resolve(code, null, args);
    }

    /**
     * 根据消息键、默认文案和参数获取消息；所有消息源均找不到时返回 defaultMessage。
     */
    public static String message(String code, String defaultMessage, Object... args)
    {
        return resolve(code, defaultMessage, args);
    }

    private static String resolve(String code, String defaultMessage, Object... args)
    {
        if (StringUtils.isEmpty(code))
        {
            return defaultMessage;
        }
        Locale locale = LocaleContextHolder.getLocale();

        // 1) 优先使用 Spring 容器中的 MessageSource（兼容外部自定义 messages 配置）
        try
        {
            MessageSource messageSource = SpringUtils.getBean(MessageSource.class);
            if (messageSource != null)
            {
                String msg;
                if (defaultMessage != null)
                {
                    msg = messageSource.getMessage(code, args, defaultMessage, locale);
                }
                else
                {
                    try
                    {
                        msg = messageSource.getMessage(code, args, locale);
                    }
                    catch (NoSuchMessageException e)
                    {
                        msg = null;
                    }
                }
                if (msg != null && !msg.equals(code))
                {
                    return msg;
                }
            }
        }
        catch (Exception | LinkageError ignored)
        {
            // 纯单测/非 Spring 环境或 MessageSource 未注册时，走 ResourceBundle 兜底
        }

        // 2) classpath ResourceBundle 兜底（UTF-8 properties）
        try
        {
            ResourceBundle bundle = ResourceBundle.getBundle(BUNDLE_BASENAME, locale);
            if (bundle != null && bundle.containsKey(code))
            {
                String pattern = bundle.getString(code);
                if (pattern != null)
                {
                    return (args != null && args.length > 0) ? new MessageFormat(pattern, locale).format(args) : pattern;
                }
            }
        }
        catch (Exception ignored)
        {
            // 资源文件缺失时回退默认文案
        }

        return defaultMessage;
    }
}
