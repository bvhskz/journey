package com.journey.api.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 大模型唯一允许输出的行程项，对应契约 {@code CandidateItem}。
 *
 * <p><b>越权防护（T12）</b>：本记录<b>只有这 4 个字段</b>。模型即使返回
 * {@code durationMin} / {@code environment} / {@code startTime} 等字段，
 * 反序列化时会被丢弃，<b>响应与落库都不会包含</b>——这些字段由类别规则与调度补齐。
 */
public record CandidateItemDto(

        @Min(value = 1, message = "天序号从 1 开始")
        @Max(value = 7, message = "天序号最大 7")
        Integer dayNo,

        @Min(value = 1, message = "当天序号从 1 开始")
        @Max(value = 10, message = "每天最多 10 项")
        Integer orderNo,

        @NotBlank(message = "景点名称不能为空")
        @Size(max = 128, message = "景点名称长度不得超过 128")
        String name,

        @Size(max = 64, message = "城市提示长度不得超过 64")
        String cityHint
) {
}