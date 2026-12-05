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
