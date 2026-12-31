package com.aierp.service;

import com.aierp.model.entity.SysMessage;

import java.time.LocalDateTime;
import java.util.List;

public interface ISysMessageService {

    /** 最大失败重试次数（达到后进入死信状态 4，停止自动外发）。 */
    int MAX_NOTIFY_RETRY = 5;
    void save(SysMessage msg);
    List<SysMessage> getUnread();
    long countUnread();
    void markRead(Long id);
    void markAllRead();
    List<SysMessage> getFailedNotify();

    /**
     * 原子认领一条待重试消息（CAS UPDATE：status 2 或超时15分钟的 status 3，且 retryCount < 5）。
     * 认领成功时把状态置为 3、刷新 notify_time 并将 notify_retry_count 原子加 1。
     * 多实例或手动/定时并发时只有一个调用方能得到 true，杜绝重复推送。
     */
    boolean claimFailedNotify(Long id);

    /** 结束一次已认领的外发：成功置 1；失败按当前 notify_retry_count 置 2 或死信 4（仅更新仍处于 3 的行）。 */
    void completeNotifyAttempt(Long id, boolean success);

    /** AI 预警按业务指标指纹去重（存储标题前缀 [AI:<fingerprint>]，不受模型改写标题影响）。 */
    boolean existsRecentAiFingerprint(String fingerprint, LocalDateTime since);

    /** title 为空时只按类型判断。用于同一条预警在窗口期内不重复写入。 */
    boolean existsRecent(String type, String title, LocalDateTime since);
}
