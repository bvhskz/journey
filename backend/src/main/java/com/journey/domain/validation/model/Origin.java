package com.journey.domain.validation.model;

/**
 * 出发地；坐标可缺失，缺失时 R2.4 记 unknown。
 */
public record Origin(
        String name,
        Double lng,
        Double lat
) {
}
