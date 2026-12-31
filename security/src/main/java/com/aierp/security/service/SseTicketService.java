package com.aierp.security.service;

import com.aierp.common.ServiceException;
import com.aierp.enums.UserStatus;
import com.aierp.model.entity.SysUser;
import com.aierp.security.LoginUser;
import com.aierp.service.ISysUserService;
import com.aierp.service.SysPermissionService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.security.SecureRandom;
import java.time.Duration;
import java.util.Collections;
import java.util.HexFormat;
import java.util.regex.Pattern;

/**
 * SSE 一次性短期票据服务：用于替代 URL 携带长期 JWT（?token=）。
 * 特性：32 字节 SecureRandom 随机 64 位十六进制、90 秒 TTL、Lua GET+DEL 原子单次消费、
 * 兑换时实时查询数据库校验账号状态并构建权限、不产生任何长期 login_tokens 会话。
 */
@Component
public class SseTicketService {

    private static final Logger log = LoggerFactory.getLogger(SseTicketService.class);

    public static final long TTL_SECONDS = 90L;
    private static final String KEY_PREFIX = "sse_ticket:";
    private static final Pattern TICKET_PATTERN = Pattern.compile("^[0-9a-f]{64}$");

    private static final String GET_DEL_LUA =
            "local v = redis.call('get', KEYS[1]); if v then redis.call('del', KEYS[1]); end; return v";
    private static final DefaultRedisScript<String> GET_DEL_SCRIPT = new DefaultRedisScript<>(GET_DEL_LUA, String.class);

    private static final SecureRandom RANDOM = new SecureRandom();

    private final StringRedisTemplate stringRedisTemplate;
    private final ISysUserService userService;
    private final SysPermissionService permissionService;

    public SseTicketService(StringRedisTemplate stringRedisTemplate, ISysUserService userService,
                            SysPermissionService permissionService) {
        this.stringRedisTemplate = stringRedisTemplate;
        this.userService = userService;
        this.permissionService = permissionService;
    }

    /** 为已认证用户签发一次性 SSE 短期票据。 */
    public String issueTicket(Long userId) {
        if (userId == null) {
            throw new ServiceException("未登录，无法签发 SSE 票据");
        }
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String ticket = HexFormat.of().formatHex(bytes);
        stringRedisTemplate.opsForValue().set(KEY_PREFIX + ticket, String.valueOf(userId), Duration.ofSeconds(TTL_SECONDS));
        return ticket;
    }

    /**
     * 原子消费票据并返回对应的最新 LoginUser。
     * 票据格式非法、已使用/过期、Redis 异常、用户不存在/停用/已删除或权限加载失败均返回 null。
     */
    public LoginUser consumeAndLoadUser(String ticket) {
        if (ticket == null || !TICKET_PATTERN.matcher(ticket).matches()) {
            return null;
        }
        String userIdStr;
        try {
            userIdStr = stringRedisTemplate.execute(GET_DEL_SCRIPT, Collections.singletonList(KEY_PREFIX + ticket));
        } catch (Exception e) {
            log.warn("消费 SSE 票据 Redis 异常: {}", e.toString());
            return null;
        }
        if (userIdStr == null || userIdStr.length() > 18 || userIdStr.chars().anyMatch(ch -> ch < '0' || ch > '9')) {
            return null;
        }
        try {
            long userId = Long.parseLong(userIdStr);
            SysUser user = userService.selectUserById(userId);
            if (user == null
                    || UserStatus.DISABLE.getCode().equals(user.getStatus())
                    || UserStatus.DELETED.getCode().equals(user.getDelFlag())) {
                log.info("SSE 票据对应账号不存在或已停用/删除，拒绝建立连接: userId={}", userId);
                return null;
            }
            return new LoginUser(user.getUserId(), user.getDeptId(), user, permissionService.getMenuPermission(user));
        } catch (Exception e) {
            log.error("根据 SSE 票据加载用户权限失败: {}", e.toString());
            return null;
        }
    }
}
