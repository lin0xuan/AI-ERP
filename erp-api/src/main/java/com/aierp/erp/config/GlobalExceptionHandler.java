package com.aierp.erp.config;

import com.aierp.common.AjaxResult;
import com.aierp.common.ServiceException;
import com.aierp.common.exception.BaseException;
import com.aierp.enums.HttpStatus;
import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.BindException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingPathVariableException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.Locale;
import java.util.UUID;

/**
 * 全局异常脱敏与统一响应码映射（L-03）。
 *
 * 设计原则：
 * 1. 绝不拦截 Spring Security 的 AccessDeniedException / AuthenticationException，交由 ExceptionTranslationFilter
 *    触发 {@code AccessDeniedExceptionHandler}(HTTP 403, code=403) 与 {@code AuthenticationExceptionHandler}(HTTP 401, code=401)；
 * 2. 参数/方法/媒体类型错误使用真实 HTTP 状态码 + 中文 msg，前端 request.ts 非 2xx 分支统一弹 serverMsg；
 * 3. 业务异常 ServiceException 与数据约束冲突返回 HTTP 200 + 统一业务拒绝码 2001（与 request.ts 业务分支及 L3 压测契约一致），
 *    文案经安全清洗，绝不透传 SQL/堆栈/类名；
 * 4. 未知异常生成 traceId 写入 X-Trace-Id 响应头与中文提示，完整堆栈只进服务端日志。
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    /**
     * 清洗面向客户端的消息：若包含 SQL、堆栈、类名、换行等内部特征或超长文本，替换为安全兜底文案。
     */
    public static String safeClientMessage(String raw, String fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        String s = raw.trim();
        if (s.length() > 200) {
            return fallback;
        }
        String lower = s.toLowerCase(Locale.ROOT);
        String[] forbidden = {"exception", "sql", "jdbc", "mybatis", "caused by", "\n", "\r",
                "select ", "insert into", "delete from", "com.aierp", "hikari", ".java:", "stacktrace"};
        for (String token : forbidden) {
            if (lower.contains(token)) {
                return fallback;
            }
        }
        return s;
    }

    private String fieldErrorMessage(BindException ex) {
        FieldError fe = ex.getBindingResult().getFieldError();
        if (fe != null) {
            return safeClientMessage(fe.getDefaultMessage(), "参数校验未通过：" + fe.getField());
        }
        return "请求参数校验未通过";
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<AjaxResult> handleMethodArgumentNotValid(MethodArgumentNotValidException ex) {
        return ResponseEntity.status(400).body(AjaxResult.error(HttpStatus.BAD_REQUEST, fieldErrorMessage(ex)));
    }

    @ExceptionHandler(BindException.class)
    public ResponseEntity<AjaxResult> handleBindException(BindException ex) {
        return ResponseEntity.status(400).body(AjaxResult.error(HttpStatus.BAD_REQUEST, fieldErrorMessage(ex)));
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<AjaxResult> handleConstraintViolation(ConstraintViolationException ex) {
        String msg = ex.getConstraintViolations().stream().findFirst()
                .map(v -> safeClientMessage(v.getMessage(), "参数校验未通过"))
                .orElse("参数校验未通过");
        return ResponseEntity.status(400).body(AjaxResult.error(HttpStatus.BAD_REQUEST, msg));
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class,
            MissingServletRequestParameterException.class, MissingPathVariableException.class})
    public ResponseEntity<AjaxResult> handleParamFormatException(Exception ex) {
        String msg = "请求参数格式不正确";
        if (ex instanceof MethodArgumentTypeMismatchException typeEx) {
            msg = "参数类型不匹配：" + typeEx.getName();
        } else if (ex instanceof MissingServletRequestParameterException missing) {
            msg = "缺少必填参数：" + missing.getParameterName();
        } else if (ex instanceof MissingPathVariableException pathEx) {
            msg = "缺少路径参数：" + pathEx.getVariableName();
        } else if (ex instanceof HttpMessageNotReadableException) {
            msg = "请求体格式不正确，请检查 JSON 内容";
        }
        return ResponseEntity.status(400).body(AjaxResult.error(HttpStatus.BAD_REQUEST, msg));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<AjaxResult> handleIllegalArgument(IllegalArgumentException ex) {
        log.debug("非法参数异常: {}", ex.getMessage());
        return ResponseEntity.status(400).body(AjaxResult.error(HttpStatus.BAD_REQUEST,
                safeClientMessage(ex.getMessage(), "请求参数不合法")));
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<AjaxResult> handleMethodNotSupported(HttpRequestMethodNotSupportedException ex) {
        return ResponseEntity.status(405).body(AjaxResult.error(405, "请求方式不支持，请检查请求方法"));
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<AjaxResult> handleMediaTypeNotSupported(HttpMediaTypeNotSupportedException ex) {
        return ResponseEntity.status(415).body(AjaxResult.error(415, "不支持的内容类型"));
    }

    @ExceptionHandler(HttpMediaTypeNotAcceptableException.class)
    public ResponseEntity<AjaxResult> handleMediaTypeNotAcceptable(HttpMediaTypeNotAcceptableException ex) {
        return ResponseEntity.status(406).body(AjaxResult.error(406, "客户端不支持当前响应格式"));
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<AjaxResult> handleNoResourceFound(NoResourceFoundException ex) {
        return ResponseEntity.status(404).body(AjaxResult.error(HttpStatus.NOT_FOUND, "请求的接口不存在"));
    }

    @ExceptionHandler(ServiceException.class)
    public ResponseEntity<AjaxResult> handleServiceException(ServiceException ex) {
        String msg = safeClientMessage(ex.getMessage(), "业务处理失败，请稍后重试");
        return ResponseEntity.ok(AjaxResult.error(msg));
    }

    @ExceptionHandler(BaseException.class)
    public ResponseEntity<AjaxResult> handleBaseException(BaseException ex) {
        String msg = safeClientMessage(ex.getMessage(), "业务处理失败，请稍后重试");
        return ResponseEntity.ok(AjaxResult.error(msg));
    }

    @ExceptionHandler({DuplicateKeyException.class, DataIntegrityViolationException.class})
    public ResponseEntity<AjaxResult> handleDataIntegrity(Exception ex) {
        log.warn("数据完整性约束异常: {}", ex.getClass().getSimpleName());
        return ResponseEntity.ok(AjaxResult.error("数据重复或违反数据完整性约束，请检查后重试"));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<AjaxResult> handleUnknown(Exception ex) {
        // 关键防线：Exception.class 兜底处理器同样匹配 AccessDeniedException / AuthenticationException，
        // 一旦在此返回 200 业务错误，Spring Security ExceptionTranslationFilter 的 403/401 处理器就被绕过。
        // 因此安全异常（含最多 3 层包装）一律原样抛出，交由 Security 链处理。
        Throwable securityEx = findSecurityException(ex);
        if (securityEx instanceof org.springframework.security.access.AccessDeniedException ade) {
            throw ade;
        }
        if (securityEx instanceof org.springframework.security.core.AuthenticationException ae) {
            throw ae;
        }
        String traceId = UUID.randomUUID().toString().replace("-", "");
        log.error("未处理的系统异常 traceId={}", traceId, ex);
        AjaxResult body = AjaxResult.error("系统繁忙，请稍后重试（流水号：" + traceId + "）");
        return ResponseEntity.ok().header("X-Trace-Id", traceId).body(body);
    }

    private static Throwable findSecurityException(Throwable ex) {
        Throwable cur = ex;
        for (int i = 0; cur != null && i < 4; i++) {
            if (cur instanceof org.springframework.security.access.AccessDeniedException
                    || cur instanceof org.springframework.security.core.AuthenticationException) {
                return cur;
            }
            if (cur.getCause() == cur) {
                break;
            }
            cur = cur.getCause();
        }
        return null;
    }
}
