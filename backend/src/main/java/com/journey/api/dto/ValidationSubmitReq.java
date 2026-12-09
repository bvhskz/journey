package com.journey.api.dto;

/**
 * 提交校验任务请求，对应契约 {@code ValidationSubmitReq}。
 *
 * <p>请求体可省略，省略等价于 {@code force=false}；{@code force=true} 时忽略
 * 10 秒幂等复用，强制新建任务。
 */
public record ValidationSubmitReq(
        Boolean force
) {
}
