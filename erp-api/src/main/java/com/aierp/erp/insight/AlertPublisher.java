package com.aierp.erp.insight;

/**
 * 预警与简报通知的发布出口：站内消息 + SSE + 可选的外部 Webhook。
 * 抽成接口便于在单测中直接记录发布内容，不依赖消息表与外部通道。
 */
public interface AlertPublisher {
    void publish(String type, String level, String title, String content, String link, boolean needNotify);
}