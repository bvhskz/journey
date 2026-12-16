package com.journey.api.common;

import com.journey.api.error.ErrorCode;

import java.util.Objects;

public record ApiResponse<T>(
        int status,
        String message,
        boolean success,
        T data,
        String traceId
) {

    public static <T> ApiResponse<T> ok(T data) {
        return new ApiResponse<>(ErrorCode.SUCCESS.getCode(), "", true, data, currentTraceId());
    }

    /**
     * 带 data 的失败响应。
     *
     * <p>用于 health 的 503：{@code status=50301} 但 {@code data} 仍需带完整的
     * HealthData（组件状态），便于调用方判断到底哪一项挂了。
     */
    public static <T> ApiResponse<T> fail(int code, String message, T data) {
        return new ApiResponse<>(code, message, false, data, TraceIdContext.current());
    }

    public static <T> ApiResponse<T> fail(ErrorCode errorCode, String message) {
        String resolvedMessage = message == null || message.isBlank()
                ? errorCode.getMessage()
                : message;
        return new ApiResponse<>(errorCode.getCode(), resolvedMessage, false, null, currentTraceId());
    }

    private static String currentTraceId() {
        return Objects.requireNonNullElse(TraceIdContext.current(), "");
    }
}
