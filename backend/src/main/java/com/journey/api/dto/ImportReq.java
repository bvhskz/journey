package com.journey.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 粘贴导入请求，对应契约 {@code ImportReq}。
 *
 * <p>{@code text} 上限 5000 字；超限返回 40001。
 * 格式示例：{@code Day 1：陈家祠 → 沙面 → 永庆坊}
 */
public record ImportReq(

        @NotBlank(message = "导入文本不能为空")
        @Size(max = 5000, message = "导入文本不得超过 5000 字")
        String text
) {
}