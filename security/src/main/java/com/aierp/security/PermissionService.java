package com.aierp.security;

import com.aierp.common.ServiceException;
import com.aierp.security.common.SecurityUtils;
import org.springframework.stereotype.Service;

import java.util.Set;

/**
 * 方法鉴权入口，供 {@code @PreAuthorize("@ss.hasPermi('...')")} 调用。
 */
@Service("ss")
public class PermissionService {

    public static final String ALL = "*:*:*";

    public boolean hasPermi(String permission) {
        if (permission == null || permission.isBlank()) {
            return false;
        }
        try {
            LoginUser loginUser = SecurityUtils.getLoginUser();
            Set<String> permissions = loginUser.getPermissions();
            if (permissions == null || permissions.isEmpty()) {
                return false;
            }
            return permissions.contains(ALL) || permissions.contains(permission.trim());
        } catch (ServiceException ex) {
            return false;
        }
    }
}
