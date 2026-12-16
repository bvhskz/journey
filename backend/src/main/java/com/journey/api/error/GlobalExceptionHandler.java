package com.journey.api.error;

import com.journey.api.common.ApiResponse;
import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.Objects;
import java.util.stream.Collectors;

@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(BizException.class)
    public ResponseEntity<ApiResponse<Void>> handleBizException(BizException ex) {
        return respond(ex.getErrorCode(), ex.getMessage());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResponse<Void>> handleMethodArgumentNotValid(MethodArgumentNotValidException ex) {
        String message = ex.getBindingResult().getAllErrors().stream()
                .map(error -> {
                    String detail = Objects.requireNonNullElse(error.getDefaultMessage(), "参数不合法");
                    if (error instanceof FieldError fieldError) {
                        return fieldError.getField() + ": " + detail;
                    }
                    return detail;
                })
                .distinct()
                .collect(Collectors.joining("; "));
        return respond(ErrorCode.BAD_REQUEST, message);
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ApiResponse<Void>> handleConstraintViolation(ConstraintViolationException ex) {
        String message = ex.getConstraintViolations().stream()
                .map(violation -> violation.getPropertyPath() + ": " + violation.getMessage())
                .distinct()
                .collect(Collectors.joining("; "));
        return respond(ErrorCode.BAD_REQUEST, message);
    }

    @ExceptionHandler(HandlerMethodValidationException.class)
    public ResponseEntity<ApiResponse<Void>> handleHandlerMethodValidation(HandlerMethodValidationException ex) {
        return respond(ErrorCode.BAD_REQUEST, "请求参数不合法");
    }

    @ExceptionHandler({MissingServletRequestParameterException.class,
            MethodArgumentTypeMismatchException.class,
            HttpMessageNotReadableException.class})
    public ResponseEntity<ApiResponse<Void>> handleMalformedRequest(Exception ex) {
        return respond(ErrorCode.BAD_REQUEST, "请求参数缺失或格式错误");
    }

    @ExceptionHandler(MissingRequestHeaderException.class)
    public ResponseEntity<ApiResponse<Void>> handleMissingHeader(MissingRequestHeaderException ex) {
        return respond(ErrorCode.UNAUTHORIZED, "缺少请求头: " + ex.getHeaderName());
    }

    @ExceptionHandler({NoResourceFoundException.class, NoHandlerFoundException.class})
    public ResponseEntity<ApiResponse<Void>> handleNotFound(Exception ex) {
        return respond(ErrorCode.NOT_FOUND, "接口不存在");
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ApiResponse<Void>> handleMethodNotSupported(HttpRequestMethodNotSupportedException ex) {
        ApiResponse<Void> body = ApiResponse.fail(
                ErrorCode.BAD_REQUEST,
                "请求方法不支持: " + Objects.requireNonNullElse(ex.getMethod(), "")
        );
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED).body(body);
    }

    /**
     * 配置读取/校验失败 → 50001（阶段五 5.3）。
     *
     * <p>显式声明而不是靠 {@code Exception} 兜底：
     * <ul>
     *   <li>日志只记<b>原因</b>（不含密钥），不打印整条堆栈污染日志；</li>
     *   <li>错误消息回给调用方「配置加载失败」，便于 admin reload 时定位；</li>
     *   <li>此时 {@code DefaultConfigService} 已保留旧快照与旧 configHash。</li>
     * </ul>
     */
    @ExceptionHandler(com.journey.application.DefaultConfigService.ConfigLoadException.class)
    public ResponseEntity<ApiResponse<Void>> handleConfigLoad(
            com.journey.application.DefaultConfigService.ConfigLoadException ex) {
        log.error("Config load failed, traceId={}, reason={}",
                com.journey.api.common.TraceIdContext.current(), ex.getMessage());
        return respond(ErrorCode.INTERNAL_ERROR,
                "配置加载失败：" + ex.getMessage());
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleUnexpected(Exception ex) {
        log.error("Unhandled exception, traceId={}", com.journey.api.common.TraceIdContext.current(), ex);
        return respond(ErrorCode.INTERNAL_ERROR, ErrorCode.INTERNAL_ERROR.getMessage());
    }

    private ResponseEntity<ApiResponse<Void>> respond(ErrorCode errorCode, String message) {
        return ResponseEntity.status(errorCode.getHttpStatus())
                .body(ApiResponse.fail(errorCode, message));
    }
}
