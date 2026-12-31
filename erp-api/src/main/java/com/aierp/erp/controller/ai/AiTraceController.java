package com.aierp.erp.controller.ai;
import com.aierp.common.AjaxResult;import com.aierp.erp.trace.AiTraceService;import com.aierp.security.common.BaseController;import lombok.RequiredArgsConstructor;import org.springframework.web.bind.annotation.*;
import com.aierp.security.annotation.AuthenticatedOnly;
@RestController @RequiredArgsConstructor @RequestMapping("/api/ai/trace") public class AiTraceController extends BaseController {
 private final AiTraceService service;
 @AuthenticatedOnly(reason = "仅查询当前登录用户本人的 AI 调用追踪数据，service 内部按 getUserId 隔离校验")
 @GetMapping public AjaxResult list(@RequestParam(required=false) String sessionId){return AjaxResult.success(service.list(getUserId(),sessionId));}
 @AuthenticatedOnly(reason = "仅查询当前登录用户本人的 AI 调用追踪数据，service 内部按 getUserId 隔离校验")
 @GetMapping("/{id}") public AjaxResult detail(@PathVariable String id){return AjaxResult.success(service.run(getUserId(),id));}
 @AuthenticatedOnly(reason = "仅查询当前登录用户本人的 AI 调用追踪数据，service 内部按 getUserId 隔离校验")
 @GetMapping("/metrics") public AjaxResult metrics(@RequestParam(required=false) String sessionId,@RequestParam(defaultValue="7") int days){return AjaxResult.success(service.latencySummary(getUserId(),sessionId,days));}
 @ExceptionHandler(IllegalArgumentException.class) public AjaxResult invalid(IllegalArgumentException ex){return AjaxResult.paramError(com.aierp.erp.config.GlobalExceptionHandler.safeClientMessage(ex.getMessage(), "请求参数不合法"));}
}
