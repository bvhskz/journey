package com.journey.domain.validation.data;

import java.math.BigDecimal;

/**
 * 价格区间（来自 {@code poi_knowledge.price_min/price_max}）；缺失时由数据提供方返回 null。
 */
public record PriceRange(
        BigDecimal min,
        BigDecimal max
) {

    /** 价格区间中点，用于 R4.2 单日人均估算。 */
    public BigDecimal midpoint() {
        return min.add(max).divide(BigDecimal.valueOf(2));
    }
}
