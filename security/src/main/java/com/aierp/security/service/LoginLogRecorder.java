package com.aierp.security.service;

import com.aierp.mapper.SysLogininforMapper;
import com.aierp.model.entity.SysLogininfor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/**
 * 登录审计日志记录器：每次尝试仅一次轻量 INSERT，审计存储故障被捕获降级为 WARN 日志，绝不阻断正常登录/登出。
 */
@Component
public class LoginLogRecorder {

    private static final Logger log = LoggerFactory.getLogger(LoginLogRecorder.class);

    public static final String STATUS_SUCCESS = "0";
    public static final String STATUS_FAIL = "1";

    private final SysLogininforMapper mapper;

    public LoginLogRecorder(SysLogininforMapper mapper) {
        this.mapper = mapper;
    }

    public void record(String username, String status, String msg, String ip) {
        try {
            SysLogininfor entity = new SysLogininfor();
            entity.setUserName(truncate(username, 50));
            entity.setIpaddr(truncate(ip, 128));
            entity.setStatus(STATUS_SUCCESS.equals(status) ? STATUS_SUCCESS : STATUS_FAIL);
            entity.setMsg(truncate(msg, 255));
            entity.setLoginTime(LocalDateTime.now());
            mapper.insert(entity);
        } catch (Exception e) {
            log.warn("写入登录审计日志失败（不阻断登录主流程）: {}", e.toString());
        }
    }

    private static String truncate(String text, int maxLen) {
        if (text == null) {
            return "";
        }
        return text.length() <= maxLen ? text : text.substring(0, maxLen);
    }
}
