package com.aierp.erp.controller.erp;

import com.aierp.common.AjaxResult;
import com.aierp.common.CursorPageResult;
import com.aierp.common.PageQuery;
import com.aierp.common.ResultVo;
import com.aierp.common.TableDataInfo;
import com.aierp.model.bo.ErpOrderShipBo;
import com.aierp.model.bo.OrderShipRequest;
import com.aierp.request.OrderSearchRequest;
import com.aierp.security.common.BaseController;
import com.aierp.service.OOrderItemService;
import com.aierp.service.OOrderService;
import lombok.AllArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@AllArgsConstructor
@RestController
@RequestMapping("/api/erp-api/order")
public class OrderController extends BaseController {
    private final OOrderService orderService;
    private final OOrderItemService orderItemService;

    @PreAuthorize("@ss.hasPermi('order:order:list')")
    @GetMapping("/list")
    public TableDataInfo list(OrderSearchRequest query, PageQuery pageQuery) {
        return getDataTable(orderService.queryPageList(query, pageQuery));
    }

    /** 订单列表深分页入口：按 (create_time, id) 游标翻页；/list 保留为 OFFSET 基准对照。 */
    @PreAuthorize("@ss.hasPermi('order:order:list')")
    @GetMapping("/cursor")
    public CursorPageResult<com.aierp.model.entity.OOrder> cursor(OrderSearchRequest query,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "20") int pageSize,
            @RequestParam(defaultValue = "true") boolean includeTotal) {
        return orderService.queryCursorPage(query, cursor, pageSize, includeTotal);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public AjaxResult invalidCursor(IllegalArgumentException ex) {
        return AjaxResult.paramError(com.aierp.erp.config.GlobalExceptionHandler.safeClientMessage(ex.getMessage(), "请求参数不合法"));
    }

    @PreAuthorize("@ss.hasPermi('order:order:query')")
    @GetMapping("/{id}")
    public AjaxResult getInfo(@PathVariable Long id) {
        return success(orderService.queryDetailById(id));
    }

    @PreAuthorize("@ss.hasPermi('order:order:list')")
    @GetMapping("/wait_dist_order_list")
    public TableDataInfo waitDistOrderList(OrderSearchRequest query, PageQuery pageQuery) {
        return getDataTable(orderService.queryWaitDistOrderPageList(query, pageQuery));
    }

    @PreAuthorize("@ss.hasPermi('order:order:list')")
    @GetMapping("/wait_dist_order_item_list")
    public TableDataInfo waitDistOrderItemList(OrderSearchRequest query, PageQuery pageQuery) {
        return getDataTable(orderItemService.queryWaitDistOrderItemPageList(query, pageQuery));
    }

    @PreAuthorize("@ss.hasPermi('order:order:ship')")
    @PostMapping("/manualShipment")
    public AjaxResult manualShipment(@RequestBody OrderShipRequest request) {
        ErpOrderShipBo ship = new ErpOrderShipBo();
        ship.setId(request.getId());
        ship.setWarehouseId(request.getWarehouseId());
        ship.setShippingCompany(request.getShippingCompany());
        ship.setShippingNumber(request.getShippingNumber());
        ship.setShippingMan(request.getShippingMan());
        ship.setShippingCost(request.getShippingCost());
        ship.setPackageAmount(request.getPackageAmount());
        ship.setLength(request.getLength());
        ship.setWidth(request.getWidth());
        ship.setHeight(request.getHeight());
        ship.setWeight(request.getWeight());
        ship.setVolume(request.getVolume());
        ship.setRemark(request.getRemark());
        ResultVo<Long> result = orderService.localManualShipmentOrder(ship, getUsername());
        return result.getCode() == 0 ? AjaxResult.success(result.getData()) : AjaxResult.error(result.getMsg());
    }
}
