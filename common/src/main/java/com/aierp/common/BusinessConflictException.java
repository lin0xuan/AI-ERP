package com.aierp.common;

import java.io.Serial;

/**
 * 并发/业务状态冲突异常：乐观锁版本不一致、单据状态机当前状态不允许该操作、库存可用量/锁定冲突等业务拒绝。
 *
 * 继承 IllegalArgumentException 以保持服务层既有 {@code assertThrows(IllegalArgumentException.class)}
 * 与 {@code catch (IllegalArgumentException)} 契约完全兼容；在 Web 层由控制器通过独立的
 * {@code @ExceptionHandler(BusinessConflictException.class)} 映射为 HTTP 200 + code=2001 业务拒绝
 * （与 AjaxResult.error、request.ts 业务提示分支及并发压测契约一致），区别于参数格式错误的 HTTP 400。
 */
public class BusinessConflictException extends IllegalArgumentException {
    @Serial
    private static final long serialVersionUID = 1L;

    public BusinessConflictException() {
        super();
    }

    public BusinessConflictException(String message) {
        super(message);
    }

    public BusinessConflictException(String message, Throwable cause) {
        super(message, cause);
    }
}
