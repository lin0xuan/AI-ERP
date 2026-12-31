package com.aierp.service;

import com.aierp.model.entity.SysAlertChannel;
import com.baomidou.mybatisplus.extension.service.IService;

import java.util.List;

public interface ISysAlertChannelService extends IService<SysAlertChannel> {

    /** 查询启用状态（status=1）的外部推送渠道列表。 */
    List<SysAlertChannel> listEnabledChannels();
}
