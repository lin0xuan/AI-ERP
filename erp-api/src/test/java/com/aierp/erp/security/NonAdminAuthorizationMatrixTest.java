package com.aierp.erp.security;

import com.aierp.model.entity.SysUser;
import com.aierp.security.LoginUser;
import com.aierp.security.PermissionService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * H-03 非超管（userId != 1、不持有 *:*:*）权限矩阵契约：有码放行、无码拒绝、无隐式通配放行。
 */
class NonAdminAuthorizationMatrixTest {

    @Configuration
    @EnableMethodSecurity
    static class MethodSecurityTestConfig {
    }

    public static class SampleService {
        @PreAuthorize("@ss.hasPermi('wms:stockOut:out')")
        public String stockOut() {
            return "stockOut";
        }

        @PreAuthorize("@ss.hasPermi('goods:goods:list')")
        public String listGoods() {
            return "goods";
        }
    }

    private AnnotationConfigApplicationContext context;
    private SampleService service;

    @BeforeEach
    void setUp() {
        context = new AnnotationConfigApplicationContext();
        context.register(MethodSecurityTestConfig.class);
        context.registerBean("ss", PermissionService.class);
        context.registerBean(SampleService.class);
        context.refresh();
        service = context.getBean(SampleService.class);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        if (context != null) context.close();
    }

    private void loginAsNonSuperAdmin(String... perms) {
        LoginUser loginUser = new LoginUser();
        loginUser.setUserId(88L);
        SysUser user = new SysUser();
        user.setUserId(88L);
        user.setUserName("non_admin_operator");
        loginUser.setUser(user);
        loginUser.setPermissions(Set.of(perms));
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(loginUser, null, List.of()));
    }

    @Test
    void nonSuperAdminOnlyExecutesExplicitlyGrantedPermissions() {
        loginAsNonSuperAdmin("goods:goods:list");
        assertEquals("goods", service.listGoods(), "已授予 goods:goods:list 应正常放行");
        assertThrows(AccessDeniedException.class, service::stockOut,
                "未授予 wms:stockOut:out 的非超管必须抛 AccessDeniedException");

        loginAsNonSuperAdmin("wms:stockOut:out");
        assertEquals("stockOut", service.stockOut());
        assertThrows(AccessDeniedException.class, service::listGoods);
    }

    @Test
    void nonSuperAdminWithEmptyPermissionsIsDeniedEvenWithNonAdminRoleKey() {
        loginAsNonSuperAdmin();
        assertThrows(AccessDeniedException.class, service::stockOut);
        assertThrows(AccessDeniedException.class, service::listGoods);
    }

    @Test
    void nonSuperAdminCannotUseFakePrefixToSatisfyExactPermission() {
        loginAsNonSuperAdmin("goods:goods:list:extra", "wms:stock");
        assertThrows(AccessDeniedException.class, service::listGoods);
        assertThrows(AccessDeniedException.class, service::stockOut);
    }
}
