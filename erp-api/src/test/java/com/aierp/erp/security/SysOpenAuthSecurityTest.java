package com.aierp.erp.security;

import com.aierp.common.AjaxResult;
import com.aierp.common.PageQuery;
import com.aierp.common.PageResult;
import com.aierp.common.TableDataInfo;
import com.aierp.erp.controller.sys.SysOpenAuthController;
import com.aierp.model.entity.SysOpenAuth;
import com.aierp.model.entity.SysUser;
import com.aierp.security.LoginUser;
import com.aierp.service.SysOpenAuthService;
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
import static org.mockito.Mockito.*;

/**
 * H-03 A 面附带安全缺陷：SysOpenAuth 密钥明文泄露、edit 全字段批量赋值越权覆盖 appKey/计数器/审计字段。
 */
@ExtendWith(MockitoExtension.class)
class SysOpenAuthSecurityTest {

    @Mock
    private SysOpenAuthService sysOpenAuthService;

    private SysOpenAuthController controller;

    @BeforeEach
    void setUp() {
        controller = new SysOpenAuthController(sysOpenAuthService);
        LoginUser loginUser = new LoginUser();
        loginUser.setUserId(99L);
        SysUser sysUser = new SysUser();
        sysUser.setUserId(99L);
        sysUser.setUserName("operator");
        loginUser.setUser(sysUser);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(loginUser, null, List.of()));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    private SysOpenAuth sample() {
        SysOpenAuth row = new SysOpenAuth();
        row.setId(1);
        row.setAppKey("ak_demo");
        row.setAppSecret("real-super-secret-value");
        row.setWhiteList("1.2.3.4");
        row.setStatus(1);
        return row;
    }

    @Test
    void listNeverReturnsPlaintextAppSecret() {
        SysOpenAuth row = sample();
        PageResult<SysOpenAuth> pr = new PageResult<>();
        pr.setRecords(List.of(row));
        pr.setTotal(1L);
        when(sysOpenAuthService.queryPageList(any(), any())).thenReturn(pr);

        TableDataInfo result = controller.list(new SysOpenAuth(), new PageQuery());

        List<?> rows = result.getRows();
        assertNotNull(rows);
        assertEquals(1, rows.size());
        SysOpenAuth returned = (SysOpenAuth) rows.get(0);
        assertEquals("******", returned.getAppSecret(), "列表接口必须将 appSecret 脱敏为固定掩码");
    }

    @Test
    void detailNeverReturnsPlaintextAppSecret() {
        when(sysOpenAuthService.getById(1L)).thenReturn(sample());

        AjaxResult res = controller.getInfo(1L);

        assertEquals(200, ((Number) res.get("code")).intValue());
        SysOpenAuth returned = (SysOpenAuth) res.get("data");
        assertNotNull(returned);
        assertEquals("******", returned.getAppSecret(), "详情接口必须将 appSecret 脱敏为固定掩码");
    }

    @Test
    void editWhitelistOnlyUpdatesAllowedFieldsAndKeepsSecretWhenMasked() {
        SysOpenAuth bo = new SysOpenAuth();
        bo.setId(7);
        bo.setAppKey("attacker-appkey");
        bo.setAppSecret("******");
        bo.setWhiteList("1.2.3.4\r\n 5.6.7.8 ");
        bo.setStatus(0);
        bo.setRemark("更新备注");
        bo.setType(20);
        bo.setRequestIp("6.6.6.6");
        bo.setRequestCount(99999);
        bo.setRequestTime(java.time.LocalDateTime.now());
        bo.setCreateBy("attacker");
        bo.setCreateTime(java.time.LocalDateTime.now().minusDays(5));

        AjaxResult res = controller.edit(bo);

        assertEquals(200, ((Number) res.get("code")).intValue());
        ArgumentCaptor<SysOpenAuth> captor = ArgumentCaptor.forClass(SysOpenAuth.class);
        verify(sysOpenAuthService, times(1)).updateById(captor.capture());
        SysOpenAuth saved = captor.getValue();
        assertEquals(Integer.valueOf(7), saved.getId());
        assertNull(saved.getAppKey(), "appKey 创建后不可修改（防越权篡改绑定关系）");
        assertNull(saved.getAppSecret(), "传入掩码 ****** 时不得覆盖数据库中的真实 appSecret");
        assertNull(saved.getRequestIp(), "禁止客户端伪造回传 IP");
        assertNull(saved.getRequestCount(), "禁止客户端篡改调用计数器");
        assertNull(saved.getRequestTime(), "禁止客户端篡改调用时间");
        assertNull(saved.getCreateBy(), "禁止篡改 createBy");
        assertNull(saved.getCreateTime(), "禁止篡改 createTime");
        assertEquals("更新备注", saved.getRemark());
        assertEquals(Integer.valueOf(0), saved.getStatus());
        assertEquals(Integer.valueOf(20), saved.getType());
        assertNotNull(saved.getWhiteList());
        assertFalse(saved.getWhiteList().contains("\r"), "白名单换行符需规范化");
        assertTrue(saved.getWhiteList().contains("1.2.3.4") && saved.getWhiteList().contains("5.6.7.8"));
    }

    @Test
    void editUpdatesSecretWhenExplicitlyProvidedAndNeverAllowsClientAuditFields() {
        SysOpenAuth bo = new SysOpenAuth();
        bo.setId(9);
        bo.setAppSecret("BrandNewSecret_0123456789abcdef");
        bo.setUpdateBy("spoofed-user");
        bo.setUpdateTime(java.time.LocalDateTime.now().minusDays(10));
        when(sysOpenAuthService.updateById(any(SysOpenAuth.class))).thenReturn(true);

        AjaxResult res = controller.edit(bo);

        assertEquals(200, ((Number) res.get("code")).intValue());
        ArgumentCaptor<SysOpenAuth> captor = ArgumentCaptor.forClass(SysOpenAuth.class);
        verify(sysOpenAuthService).updateById(captor.capture());
        SysOpenAuth saved = captor.getValue();
        assertEquals("BrandNewSecret_0123456789abcdef", saved.getAppSecret());
        assertEquals("operator", saved.getUpdateBy(), "updateBy 必须由当前登录用户写入而非前端伪造");
        assertNull(saved.getAppKey());
    }

    @Test
    void addGeneratesStrongSecretWhenBlankAndIgnoresClientAuditFields() {
        SysOpenAuth bo = new SysOpenAuth();
        bo.setAppKey("new_client_key");
        bo.setAppSecret("   ");
        bo.setRequestCount(888);
        bo.setCreateBy("spoofed");
        bo.setType(10);
        bo.setStatus(1);
        when(sysOpenAuthService.queryByAppKey("new_client_key")).thenReturn(null);
        when(sysOpenAuthService.save(any(SysOpenAuth.class))).thenReturn(true);

        AjaxResult res = controller.add(bo);

        assertEquals(200, ((Number) res.get("code")).intValue());
        ArgumentCaptor<SysOpenAuth> captor = ArgumentCaptor.forClass(SysOpenAuth.class);
        verify(sysOpenAuthService).save(captor.capture());
        SysOpenAuth saved = captor.getValue();
        assertEquals("new_client_key", saved.getAppKey());
        assertNotNull(saved.getAppSecret());
        assertTrue(saved.getAppSecret().length() >= 32 && saved.getAppSecret().matches("[0-9a-f]+"),
                "留空密钥必须由 SecureRandom 生成至少 32 位十六进制随机密钥");
        assertNull(saved.getRequestCount(), "新增时禁止写入客户端伪造的计数器");
        assertEquals("operator", saved.getCreateBy());
    }
}
