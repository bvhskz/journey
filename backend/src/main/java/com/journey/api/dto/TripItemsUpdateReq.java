package com.journey.api.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * 行程编辑集，对应契约 {@code TripItemsUpdateReq}。
 *
 * <p>覆盖式保存：服务端按 {@code dayNo} 重建 {@code trip_day} 与 {@code trip_item} 初稿。
 * 只接收用户编辑字段，durationMin / environment 等解析字段由类别规则补齐。
 * 每天 ≤10 项、固定预约项不可删除或跨天移动等业务约束在应用服务判定（42201）。
 */
public record TripItemsUpdateReq(

        @NotEmpty(message = "至少保留一天")
        @Size(max = 7, message = "天数最多 7 天")
        @Valid
        List<DayInput> days,

        @NotNull(message = "items 不能为空值")
        @Size(max = 70, message = "行程项总数不得超过 70")
        @Valid
        List<ItemInput> items,

        /** true 表示确认并锁定输入，行程状态由 DRAFT 置为 READY。 */
        Boolean lock
) {

    public record DayInput(

            @NotNull(message = "天序号不能为空")
            @Min(value = 1, message = "天序号从 1 开始")
            @Max(value = 7, message = "天序号最大 7")
            Integer dayNo,

            @Pattern(regexp = "^([01][0-9]|2[0-3]):[0-5][0-9](:[0-5][0-9])?$",
                    message = "开始时刻格式必须为 HH:mm 或 HH:mm:ss")
            String dayStartTime
    ) {
    }

    public record ItemInput(

            @NotNull(message = "天序号不能为空")
            @Min(value = 1, message = "天序号从 1 开始")
            @Max(value = 7, message = "天序号最大 7")
            Integer dayNo,

            @Min(value = 1, message = "当天序号从 1 开始")
            @Max(value = 10, message = "每天最多 10 项")
            Integer orderNo,

            @Size(max = 64, message = "高德 POI ID 长度不得超过 64")
            String amapPoiId,

            @NotBlank(message = "POI 名称不能为空")
            @Size(max = 128, message = "POI 名称长度不得超过 128")
            String poiName,

            @DecimalMin(value = "-180", message = "经度最小 -180")
            @DecimalMax(value = "180", message = "经度最大 180")
            Double lng,

            @DecimalMin(value = "-90", message = "纬度最小 -90")
            @DecimalMax(value = "90", message = "纬度最大 90")
            Double lat,

            @Pattern(regexp = "^([01][0-9]|2[0-3]):[0-5][0-9]$",
                    message = "请求开始时刻格式必须为 HH:mm")
            String requestedStartTime,

            @Min(value = 0, message = "声明通勤时长不得为负")
            @Max(value = 600, message = "声明通勤时长不得超过 600 分钟")
            Integer declaredCommuteMin,

            /** 空值表示沿用行程级设置；非空时必须是契约三值之一。 */
            @Pattern(regexp = "WALKING|DRIVING|TRANSIT|",
                    message = "交通方式只能是 WALKING / DRIVING / TRANSIT")
            String transportMode,

            Boolean fixedBooking,

            Boolean mustVisit
    ) {
    }
}
