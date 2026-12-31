package com.aierp.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("sys_message")
public class SysMessage {
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    private String type;
    private String level;
    private String title;
    private String content;
    private String link;
    private String source;
    private Integer isRead;
    private Integer needNotify;
    /**
     * 外部通知状态：0未推送/无需外发 1已推送成功 2推送失败待重试 3推送中(已原子认领) 4死信(达最大重试) 5无启用外部渠道(仅站内信)。
     */
    private Integer notifyStatus;
    /** 外部推送重试次数（首次外发失败后的重试计数，最大5次）。 */
    private Integer notifyRetryCount;
    private LocalDateTime notifyTime;
    private LocalDateTime createdTime;
    private LocalDateTime readTime;
}
