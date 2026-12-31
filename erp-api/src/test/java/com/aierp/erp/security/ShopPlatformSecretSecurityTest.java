package com.aierp.erp.security;

import com.aierp.common.AjaxResult;
import com.aierp.erp.controller.oms.ShopController;
import com.aierp.model.entity.OShopPlatform;
import com.aierp.model.entity.SysUser;
import com.aierp.security.LoginUser;
import com.aierp.service.OShopGroupService;
import com.aierp.service.OShopPlatformService;
import com.aierp.service.OShopPullLasttimeService;
import com.aierp.service.OShopService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 平台 OAuth AppSecret 属于平台级高敏感凭据：读取脱敏，修改时传掩码/留空不得覆盖库中真实密钥。
 */
@ExtendWith(MockitoExtension.class)
class ShopPlatformSecretSecurityTest {

    @Mock private OShopService shopService;
    @Mock private OShopPlatformService platformService;
    @Mock private OShopPullLasttimeService pullLasttimeService;
    @Mock private OShopGroupService shopGroupService;

    private ShopController controller;

    @BeforeEach
    void setUp() {
        controller = new ShopController(shopService, platformService, pullLasttimeService, shopGroupService);
        LoginUser loginUser = new LoginUser();
        loginUser.setUserId(66L);
        SysUser user = new SysUser();
        user.setUserId(66L);
        user.setUserName("shop_admin");
        loginUser.setUser(user);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(loginUser, null, List.of()));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    private OShopPlatform platform() {
        OShopPlatform p = new OShopPlatform();
        p.setId(1);
        p.setAppKey("platform-app-key");
        p.setAppSecret("platform-super-secret-xyz");
        p.setName("测试平台");
        return p;
    }

    @Test
    void getPlatformMasksAppSecret() {
        when(platformService.getById(any())).thenReturn(platform());
        AjaxResult res = controller.getPlatform(1L);
        OShopPlatform returned = (OShopPlatform) res.get("data");
        assertNotNull(returned);
        assertEquals("******", returned.getAppSecret(), "平台详情返回必须脱敏 appSecret");
    }

    @Test
    void platformListMasksAppSecret() {
        when(platformService.list(any(com.baomidou.mybatisplus.core.conditions.Wrapper.class))).thenReturn(List.of(platform()));
        TableDataInfoAssertHelper.assertMasked(controller.platformList(null));
    }

    static class TableDataInfoAssertHelper {
        static void assertMasked(com.aierp.common.TableDataInfo info) {
            List<?> rows = info.getRows();
            assertNotNull(rows);
            assertEquals(1, rows.size());
            assertEquals("******", ((OShopPlatform) rows.get(0)).getAppSecret(), "平台列表返回必须脱敏 appSecret");
        }
    }

    @Test
    void editKeepsStoredSecretWhenMaskedAndRestrictsEditableFields() {
        OShopPlatform stored = platform();
        when(platformService.getById(any())).thenReturn(stored);
        when(platformService.updateById(any(OShopPlatform.class))).thenReturn(true);

        OShopPlatform input = new OShopPlatform();
        input.setId(1);
        input.setAppSecret("******");
        input.setAppKey("changed-key");
        input.setRedirectUri("https://callback.example.com/oauth");
        

        AjaxResult res = controller.edit(input);
        assertEquals(200, ((Number) res.get("code")).intValue());

        ArgumentCaptor<OShopPlatform> captor = ArgumentCaptor.forClass(OShopPlatform.class);
        verify(platformService).updateById(captor.capture());
        OShopPlatform saved = captor.getValue();
        assertEquals(Integer.valueOf(1), saved.getId());
        assertEquals("platform-super-secret-xyz", saved.getAppSecret(), "传入掩码时必须保留数据库中原 AppSecret");
        assertEquals("https://callback.example.com/oauth", saved.getRedirectUri());
    }
}
