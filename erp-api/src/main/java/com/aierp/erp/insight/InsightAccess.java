package com.aierp.erp.insight;

import com.aierp.security.common.SecurityUtils;
import org.springframework.security.access.AccessDeniedException;

import java.util.Set;

/**
 * 主动经营分析接口的权限校验。
 * 管理员与 *:*:* 直接放行；已授予数据中台权限的角色无需重复授权即可查看/操作，
 * 也可以单独授予 insight:brief:read / insight:brief:generate / insight:decision:read / insight:decision:manage。
 * 中台是全域口径，scoped 账号仍由 OperationsBoundary 拦截，不在此放开。
 */
public final class InsightAccess {
    private InsightAccess() {}

    public static boolean allowed(String permission) {
        try {
            var user = SecurityUtils.getLoginUser();
            if (user == null) return false;
            return allows(user.getUserId() != null && SecurityUtils.isAdmin(user.getUserId()), user.getPermissions(), permission);
        } catch (RuntimeException ex) {
            return false;
        }
    }

    /**
     * 非 Web 请求线程（如定时推送、SSE 广播）按用户权限集合判断是否可读/操作经营分析。
     */
    public static boolean allows(boolean admin, Set<String> permissions, String permission) {
        if (admin) return true;
        if (permissions == null) return false;
        if (permissions.contains("*:*:*")) return true;
        if (permissions.contains("insight:" + permission)) return true;
        if (permissions.contains("data:center:manage")) return true;
        return permission.endsWith(":read") && permissions.contains("data:center:read");
    }

    public static void require(String permission) {
        if (!allowed(permission)) {
            throw new AccessDeniedException("需要经营分析权限：insight:" + permission);
        }
    }

    public static Long currentUserId() {
        try {
            return SecurityUtils.getUserId();
        } catch (RuntimeException ex) {
            return null;
        }
    }
}