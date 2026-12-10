package com.journey.domain.validation.analysis;

import com.journey.domain.validation.data.PriceRange;
import com.journey.domain.validation.model.PlanItem;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * 单日人均花费估算：Σ(price_min + price_max)/2。
 *
 * <p>价格缺失不按 0 元计算：只要有一项返回 null，结果标记为不完整，
 * 由 R4.2 记 unknown 并列出缺失 POI。
 */
public final class BudgetEstimator {

    private BudgetEstimator() {
    }

    public record Estimate(BigDecimal perCapita, List<String> missingPoiNames) {

        public Estimate {
            missingPoiNames = missingPoiNames == null ? List.of() : List.copyOf(missingPoiNames);
        }

        public boolean complete() {
            return missingPoiNames.isEmpty();
        }
    }

    public static Estimate estimate(List<PlanItem> items, Function<PlanItem, PriceRange> priceOf) {
        BigDecimal sum = BigDecimal.ZERO;
        List<String> missing = new ArrayList<>();
        if (items != null) {
            for (PlanItem item : items) {
                PriceRange price = priceOf.apply(item);
                if (price == null || price.min() == null || price.max() == null) {
                    missing.add(item.poiName());
                } else {
                    sum = sum.add(price.midpoint());
                }
            }
        }
        return new Estimate(sum.setScale(2, RoundingMode.HALF_UP), missing);
    }
}
