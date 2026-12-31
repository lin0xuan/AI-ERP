package com.aierp.erp.controller.oms.tao;


import com.aierp.common.AjaxResult;
import com.aierp.model.bo.TaoOrderShipBo;
import com.aierp.security.common.BaseController;
import lombok.AllArgsConstructor;
import lombok.extern.java.Log;
import org.springframework.web.bind.annotation.*;
import org.springframework.security.access.prepost.PreAuthorize;

@Log
@AllArgsConstructor
@RestController
@RequestMapping("/api/oms-api/tao/ship")
public class TaoShipController extends BaseController {

    @PreAuthorize("@ss.hasPermi('order:order:ship')")
    @PostMapping("/order_ship")
    @ResponseBody
    public AjaxResult orderShip(@RequestBody TaoOrderShipBo bo) {
        log.info("接收到oms发货通知：开始推送到tao平台");
        String tid= bo.getTid();
        return success();
    }
}
