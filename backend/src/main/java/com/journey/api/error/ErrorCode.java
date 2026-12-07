package com.journey.api.error;

import org.springframework.http.HttpStatus;

public enum ErrorCode {

    SUCCESS(0, HttpStatus.OK, "成功"),
    BAD_REQUEST(40001, HttpStatus.BAD_REQUEST, "请求参数缺失或格式错误"),
    UNAUTHORIZED(40101, HttpStatus.UNAUTHORIZED, "未携带邀请码或会话失效"),
    FORBIDDEN(40301, HttpStatus.FORBIDDEN, "邀请码错误或无权限"),
    NOT_FOUND(40401, HttpStatus.NOT_FOUND, "行程、报告或任务不存在"),
    CONFLICT(40901, HttpStatus.CONFLICT, "任务重复提交或状态冲突"),
    UNPROCESSABLE(42201, HttpStatus.UNPROCESSABLE_CONTENT, "行程内容不满足业务约束"),
    TOO_MANY_REQUESTS(42901, HttpStatus.TOO_MANY_REQUESTS, "触发限流"),
    INTERNAL_ERROR(50001, HttpStatus.INTERNAL_SERVER_ERROR, "服务内部错误"),
    BAD_GATEWAY(50201, HttpStatus.BAD_GATEWAY, "外部接口返回异常"),
    SERVICE_UNAVAILABLE(50301, HttpStatus.SERVICE_UNAVAILABLE, "依赖不可用");

    private final int code;
    private final HttpStatus httpStatus;
    private final String message;

    ErrorCode(int code, HttpStatus httpStatus, String message) {
        this.code = code;
        this.httpStatus = httpStatus;
        this.message = message;
    }

    public int getCode() {
        return code;
    }

    public HttpStatus getHttpStatus() {
        return httpStatus;
    }

    public String getMessage() {
        return message;
    }
}
