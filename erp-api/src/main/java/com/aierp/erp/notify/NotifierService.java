package com.aierp.erp.notify;

import com.aierp.model.entity.SysAlertChannel;
import com.aierp.service.ISysAlertChannelService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class NotifierService {

    private final ISysAlertChannelService channelService;
    private final FeishuNotifier feishuNotifier;
    private final DingTalkNotifier dingTalkNotifier;
    private final WeChatNotifier weChatNotifier;

    public boolean hasEnabledChannels() {
        return !channelService.listEnabledChannels().isEmpty();
    }

    public boolean notifyAll(String title, String content) {
        List<SysAlertChannel> channels = channelService.listEnabledChannels();
        if (channels.isEmpty()) {
            log.warn("未配置启用的外部推送渠道，notifyAll 未执行任何外部送达，返回 false");
            return false;
        }

        boolean allOk = true;
        for (SysAlertChannel ch : channels) {
            try {
                boolean ok = switch (ch.getChannelType()) {
                    case "FEISHU" -> feishuNotifier.notify(ch.getWebhookUrl(), title, content);
                    case "DINGTALK" -> dingTalkNotifier.notify(ch.getWebhookUrl(), ch.getSecret(), title, content);
                    case "WECHAT" -> weChatNotifier.notify(ch.getWebhookUrl(), title, content);
                    default -> false;
                };
                if (!ok) {
                    allOk = false;
                    log.warn("渠道 {} 推送失败", ch.getChannelName());
                }
            } catch (Exception e) {
                allOk = false;
                log.error("渠道 {} 推送异常", ch.getChannelName(), e);
            }
        }
        return allOk;
    }
}
