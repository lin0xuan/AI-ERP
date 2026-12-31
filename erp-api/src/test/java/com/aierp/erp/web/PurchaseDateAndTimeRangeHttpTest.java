package com.aierp.erp.web;

import com.aierp.common.ResultVo;
import com.aierp.erp.config.JacksonLocalDateTimeConfig;
import com.aierp.erp.controller.erp.PurchaseOrderController;
import com.aierp.erp.controller.erp.PurchaseOrderShipController;
import com.aierp.erp.controller.sys.SysConfigController;
import com.aierp.erp.controller.sys.SysDictTypeController;
import com.aierp.erp.controller.sys.SysRoleController;
import com.aierp.model.SysDictType;
import com.aierp.model.entity.ErpPurchaseOrderShip;
import com.aierp.model.entity.SysConfig;
import com.aierp.model.entity.SysRole;
import com.aierp.model.request.PurchaseOrderOptionRequest;
import com.aierp.model.request.PurchaseOrderStockInBo;
import com.aierp.security.LoginUser;
import com.aierp.security.PermissionService;
import com.aierp.service.ErpPurchaseOrderService;
import com.aierp.service.ErpPurchaseOrderShipService;
import com.aierp.service.ISysDictTypeService;
import com.aierp.service.ISysRoleService;
import com.aierp.service.SysConfigService;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * H-04 / MH-04 HTTP 层回归：通过 Spring MockMvc + Jackson3 HttpMessageConverter 走真实 @RequestBody / GET 参数绑定，
 * 不启动 Spring 上下文、不连数据库，Mockito 隔离 Service 层。
 */
class PurchaseDateAndTimeRangeHttpTest {

    private ErpPurchaseOrderShipService shipService;
    private ErpPurchaseOrderService orderService;
    private SysConfigService configService;
    private ISysDictTypeService dictTypeService;
    private ISysRoleService roleService;

    private MockMvc shipMvc;
    private MockMvc orderMvc;
    private MockMvc configMvc;
    private MockMvc dictMvc;
    private MockMvc roleMvc;

    private MockMvc mvcOf(Object controller) {
        JsonMapper.Builder builder = JsonMapper.builder().findAndAddModules();
        new JacksonLocalDateTimeConfig().lenientLocalDateTimeCustomizer().customize(builder);
        JsonMapper mapper = builder.build();
        JacksonJsonHttpMessageConverter converter = new JacksonJsonHttpMessageConverter(mapper);
        return MockMvcBuilders.standaloneSetup(controller).setMessageConverters(converter).build();
    }

    @BeforeAll
    static void initTableInfo() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, SysConfig.class);
    }

    @BeforeEach
    void setUp() {
        LoginUser loginUser = mock(LoginUser.class);
        when(loginUser.getUserId()).thenReturn(1L);
        when(loginUser.getUsername()).thenReturn("admin");
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(loginUser, "test", List.of()));

        shipService = mock(ErpPurchaseOrderShipService.class);
        orderService = mock(ErpPurchaseOrderService.class);
        configService = mock(SysConfigService.class);
        dictTypeService = mock(ISysDictTypeService.class);
        roleService = mock(ISysRoleService.class);

        shipMvc = mvcOf(new PurchaseOrderShipController(shipService));
        orderMvc = mvcOf(new PurchaseOrderController(orderService));
        configMvc = mvcOf(new SysConfigController(configService, mock(PermissionService.class)));

        SysDictTypeController dictController = new SysDictTypeController();
        ReflectionTestUtils.setField(dictController, "dictTypeService", dictTypeService);
        dictMvc = mvcOf(dictController);

        SysRoleController roleController = new SysRoleController();
        ReflectionTestUtils.setField(roleController, "roleService", roleService);
        roleMvc = mvcOf(roleController);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void confirmReceiptHttpParsesSpaceAndDateOnlyStringsIntoEntity() throws Exception {
        when(shipService.updateScmPurchaseOrderShip(any())).thenReturn(1);

        shipMvc.perform(put("/api/erp-api/erp/purchase/ship/confirmReceipt")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"id\":101,\"shipTime\":\"2026-12-31 10:20:30\",\"receiptTime\":\"2026-12-31\"}"))
                .andExpect(status().isOk());

        ArgumentCaptor<ErpPurchaseOrderShip> captor = ArgumentCaptor.forClass(ErpPurchaseOrderShip.class);
        verify(shipService).updateScmPurchaseOrderShip(captor.capture());
        assertEquals(LocalDateTime.of(2026, 12, 31, 10, 20, 30), captor.getValue().getShipTime());
        assertEquals(LocalDateTime.of(2026, 12, 31, 0, 0, 0), captor.getValue().getReceiptTime());
    }

    @Test
    void confirmReceiptHttpRejectsInvalidCalendarAndGarbageWith400BeforeService() throws Exception {
        for (String bad : List.of("2026-02-30", "2026-13-01", "yyyy-12-Th", "not-date")) {
            shipMvc.perform(put("/api/erp-api/erp/purchase/ship/confirmReceipt")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"id\":101,\"receiptTime\":\"" + bad + "\"}"))
                    .andExpect(status().isBadRequest());
        }
        verify(shipService, never()).updateScmPurchaseOrderShip(any());
    }

    @Test
    void updateStatusHttpParsesDateOnlySupplierDeliveryAndRejectsBadWith400() throws Exception {
        when(orderService.updateScmPurchaseOrder(any())).thenReturn(1);

        orderMvc.perform(put("/api/erp-api/erp/purchase/updateStatus")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"id\":202,\"optionType\":\"SupplierShip\",\"supplierDeliveryTime\":\"2026-12-31\"}"))
                .andExpect(status().isOk());

        ArgumentCaptor<PurchaseOrderOptionRequest> captor = ArgumentCaptor.forClass(PurchaseOrderOptionRequest.class);
        verify(orderService).updateScmPurchaseOrder(captor.capture());
        assertEquals(LocalDateTime.of(2026, 12, 31, 0, 0), captor.getValue().getSupplierDeliveryTime());

        orderMvc.perform(put("/api/erp-api/erp/purchase/updateStatus")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"id\":202,\"optionType\":\"SupplierShip\",\"supplierDeliveryTime\":\"yyyy-12-Th\"}"))
                .andExpect(status().isBadRequest());
        verify(orderService, times(1)).updateScmPurchaseOrder(any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void createStockInHttpParsesReceiptDateOnlyIntoBoAndRejectsBadWith400() throws Exception {
        ResultVo<Long> okResult = mock(ResultVo.class);
        when(okResult.getCode()).thenReturn(0);
        when(shipService.createStockInEntry(any(), any(), any())).thenReturn(okResult);

        shipMvc.perform(post("/api/erp-api/erp/purchase/ship/createStockInEntry")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"id\":303,\"warehouseId\":1,\"receiptTime\":\"2026-12-31\"}"))
                .andExpect(status().isOk());

        ArgumentCaptor<PurchaseOrderStockInBo> captor = ArgumentCaptor.forClass(PurchaseOrderStockInBo.class);
        verify(shipService).createStockInEntry(captor.capture(), eq(1L), eq("admin"));
        assertEquals(LocalDateTime.of(2026, 12, 31, 0, 0), captor.getValue().getReceiptTime());
        assertEquals("admin", captor.getValue().getCreateBy());

        shipMvc.perform(post("/api/erp-api/erp/purchase/ship/createStockInEntry")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"id\":303,\"warehouseId\":1,\"receiptTime\":\"2026-12-32\"}"))
                .andExpect(status().isBadRequest());
        verify(shipService, times(1)).createStockInEntry(any(), any(), any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void configDictRoleTimeRangeHttpBindExpectedParameterLocations() throws Exception {
        Page<SysConfig> page = new Page<>(1, 10);
        page.setRecords(List.of());
        page.setTotal(0);
        when(configService.page(any(), any())).thenReturn(page);
        when(dictTypeService.selectDictTypeList(any())).thenReturn(List.of());
        when(roleService.selectRoleList(any())).thenReturn(List.of());

        // 1) config 修复后传顶层 beginTime/endTime -> 进入 wrapper 参数值（YYYY-MM-DD HH:mm:ss 范围）
        configMvc.perform(get("/api/sys-api/system/config/list")
                        .param("pageIndex", "1").param("pageSize", "10")
                        .param("beginTime", "2026-01-01").param("endTime", "2026-12-31"))
                .andExpect(status().isOk());
        ArgumentCaptor<Wrapper<SysConfig>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(configService).page(any(), wrapperCaptor.capture());
        AbstractWrapper<?, ?, ?> w1 = (AbstractWrapper<?, ?, ?>) wrapperCaptor.getValue();
        String sql1 = w1.getSqlSegment();
        Map<String, Object> pairs = w1.getParamNameValuePairs();
        assertTrue(sql1.contains(">=") && sql1.contains("<="), "顶层 beginTime/endTime 应拼入范围 SQL：" + sql1);
        assertTrue(pairs.containsValue("2026-01-01 00:00:00"), "顶层 beginTime 应进入 create_time >= 参数，实际：" + pairs);
        assertTrue(pairs.containsValue("2026-12-31 23:59:59"), "顶层 endTime 应进入 create_time <= 参数，实际：" + pairs);

        // 2) 反例验证机制：若传旧版嵌套 params[beginTime]，SysConfig 顶层字段为 null，不会拼入范围参数
        configMvc.perform(get("/api/sys-api/system/config/list")
                        .param("pageIndex", "1").param("pageSize", "10")
                        .param("params[beginTime]", "2026-01-01").param("params[endTime]", "2026-12-31"))
                .andExpect(status().isOk());
        verify(configService, times(2)).page(any(), wrapperCaptor.capture());
        AbstractWrapper<?, ?, ?> w2 = (AbstractWrapper<?, ?, ?>) wrapperCaptor.getValue();
        String sql2 = w2.getSqlSegment();
        Map<String, Object> nestedPairs = w2.getParamNameValuePairs();
        assertFalse(sql2.contains(">="), "旧版 params[...] 不应拼入 >= 条件：" + sql2);
        assertFalse(nestedPairs.containsValue("2026-01-01 00:00:00"), "旧版 params[...] 对 SysConfig 必然失效：" + nestedPairs);

        // 3) dict 与 role 继承 BaseEntity，前端 addDateRange 传 params[beginTime] 正确绑定到 params Map（与 XML OGNL 一致）
        dictMvc.perform(get("/api/sys-api/system/dict/type/list")
                        .param("params[beginTime]", "2026-01-01").param("params[endTime]", "2026-12-31"))
                .andExpect(status().isOk());
        ArgumentCaptor<SysDictType> dictCaptor = ArgumentCaptor.forClass(SysDictType.class);
        verify(dictTypeService).selectDictTypeList(dictCaptor.capture());
        assertEquals("2026-01-01", dictCaptor.getValue().getParams().get("beginTime"));
        assertEquals("2026-12-31", dictCaptor.getValue().getParams().get("endTime"));

        roleMvc.perform(get("/api/sys-api/system/role/list")
                        .param("params[beginTime]", "2026-01-01").param("params[endTime]", "2026-12-31"))
                .andExpect(status().isOk());
        ArgumentCaptor<SysRole> roleCaptor = ArgumentCaptor.forClass(SysRole.class);
        verify(roleService).selectRoleList(roleCaptor.capture());
        assertEquals("2026-01-01", roleCaptor.getValue().getParams().get("beginTime"));
        assertEquals("2026-12-31", roleCaptor.getValue().getParams().get("endTime"));
    }
}
