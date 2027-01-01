package com.aierp.erp.operations;

import com.aierp.common.AjaxResult;
import com.aierp.security.common.SecurityUtils;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.annotation.*;
import java.util.*;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/erp-api/operations")
public class OperationsController {
    private final OperationsService service;
    public static OperationsService.Actor actor() {
        var u=SecurityUtils.getLoginUser();
        return new OperationsService.Actor(u.getUserId(),SecurityUtils.isAdmin(u.getUserId()) || u.getPermissions()!=null && u.getPermissions().contains("*:*:*"),u.getPermissions()==null?Set.of():u.getPermissions());
    }
    @GetMapping("/inventory") public AjaxResult inventory(@RequestParam(defaultValue="1") int page) {return AjaxResult.success(service.inventories(actor(),page));}
    @GetMapping("/ledger/{id}") public AjaxResult ledger(@PathVariable long id,@RequestParam(defaultValue="1") int page) {return AjaxResult.success(service.ledger(actor(),id,page));}
    @GetMapping("/documents") public AjaxResult documents(@RequestParam(defaultValue="1") int page) {return AjaxResult.success(service.documents(actor(),page));}
    @GetMapping("/documents/{id}") public AjaxResult document(@PathVariable String id) {return AjaxResult.success(service.detail(actor(),id));}
    @PostMapping("/documents") public AjaxResult create(@RequestBody OperationsService.Draft draft) {return AjaxResult.success(service.create(actor(),draft));}
    @PostMapping("/documents/{id}/actions") public AjaxResult act(@PathVariable String id,@RequestBody OperationsService.Action action) {return AjaxResult.success(service.act(actor(),id,action));}
    @GetMapping("/policies") public AjaxResult policies() {return AjaxResult.success(service.policies(actor()));}
    @PutMapping("/policies") public AjaxResult policy(@RequestBody OperationsService.Policy body) {service.savePolicy(actor(),body);return AjaxResult.success();}
    @GetMapping("/grants") public AjaxResult grants() {return AjaxResult.success(service.grants(actor()));}
    @PutMapping("/grants") public AjaxResult grant(@RequestBody OperationsService.Grant body) {service.grant(actor(),body);return AjaxResult.success();}
    @GetMapping("/fields") public AjaxResult fields(@RequestParam String kind) {return AjaxResult.success(service.fields(actor(),kind));}
    @PutMapping("/fields") public AjaxResult field(@RequestBody OperationsService.Field body) {service.saveField(actor(),body);return AjaxResult.success();}
    @GetMapping("/replenishment") public AjaxResult replenishment(@RequestParam(defaultValue="1") int page) {return AjaxResult.success(service.replenishment(actor(),page));}
    @PutMapping("/replenishment") public AjaxResult reorder(@RequestBody OperationsService.Reorder body) {service.saveReorder(actor(),body);return AjaxResult.success();}
    @PostMapping("/replenishment/{id}") public AjaxResult replenish(@PathVariable long id,@RequestBody Map<String,String> body) {return AjaxResult.success(service.replenish(actor(),id,body.get("requestKey")));}
    @GetMapping("/audit") public AjaxResult audit(@RequestParam(defaultValue="1") int page) {return AjaxResult.success(service.configurationAudit(actor(),page));}
    @GetMapping("/master") public AjaxResult master(@RequestParam String kind,@RequestParam long recordId) {return AjaxResult.success(service.master(actor(),kind,recordId));}
    @PutMapping("/master") public AjaxResult master(@RequestBody OperationsService.Master body) {service.saveMaster(actor(),body);return AjaxResult.success();}
    @ExceptionHandler(com.aierp.common.BusinessConflictException.class) public org.springframework.http.ResponseEntity<AjaxResult> conflict(com.aierp.common.BusinessConflictException ex) {
        // 乐观锁版本/单据状态机/库存可用量冲突属于业务拒绝：HTTP 200 + code=2001（与 request.ts 业务提示及压测契约一致）；
        // 普通 IllegalArgumentException 参数格式错误仍走 invalid 返回 HTTP 400（BUG-104 契约保持不变）。
        return org.springframework.http.ResponseEntity.ok(AjaxResult.error(
                com.aierp.erp.config.GlobalExceptionHandler.safeClientMessage(ex.getMessage(), "业务状态已变化或库存不足，请刷新后重试")));
    }
    @ExceptionHandler(IllegalArgumentException.class) public org.springframework.http.ResponseEntity<AjaxResult> invalid(IllegalArgumentException ex) {
        return org.springframework.http.ResponseEntity.badRequest().body(AjaxResult.error(com.aierp.enums.HttpStatus.BAD_REQUEST,
                com.aierp.erp.config.GlobalExceptionHandler.safeClientMessage(ex.getMessage(), "请求参数不合法")));
    }
    @ExceptionHandler(AccessDeniedException.class) public org.springframework.http.ResponseEntity<AjaxResult> denied(AccessDeniedException ex) {
        // 本方法在控制器内部显式处理时，也必须返回 HTTP 403 + code=403（与 Security AccessDeniedExceptionHandler 语义一致）
        return org.springframework.http.ResponseEntity.status(com.aierp.enums.HttpStatus.FORBIDDEN)
                .body(AjaxResult.error(com.aierp.enums.HttpStatus.FORBIDDEN, "无权限执行此操作，请联系管理员授权"));
    }
}
