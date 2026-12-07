package com.journey.api.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 出发地，对应契约 {@code Origin}。可只给出名称，坐标缺失时相关通勤规则记 unknown。
 */
public record OriginDto(

        @NotBlank(message = "出发地名称不能为空")
        @Size(max = 128, message = "出发地名称长度不得超过 128")
        String name,

        @DecimalMin(value = "-180", message = "经度范围 -180~180")
        @DecimalMax(value = "180", message = "经度范围 -180~180")
        Double lng,

        @DecimalMin(value = "-90", message = "纬度范围 -90~90")
        @DecimalMax(value = "90", message = "纬度范围 -90~90")
        Double lat
) {
}