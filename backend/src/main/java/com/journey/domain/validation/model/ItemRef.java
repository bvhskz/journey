package com.journey.domain.validation.model;

/**
 * 发现条目的定位引用。
 *
 * <p>项级规则 orderNo 为 1–10；日级规则 orderNo=0；trip 级规则整体为 null（契约 v2.0.1）。
 */
public record ItemRef(
        Integer dayNo,
        Integer orderNo
) {
}
