package com.journey.domain.validation.analysis;

import com.journey.domain.validation.util.NameUtil;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 偏好覆盖计算：规范化后的精确标签比对。
 *
 * <p>coverage = 命中偏好数 / 偏好总数；标签为空或仅空白的偏好不计入分母。
 */
public final class PreferenceScorer {

    private PreferenceScorer() {
    }

    public record CoverageResult(List<String> hitTags, List<String> missedTags,
                                 double coverage, int preferenceCount) {
    }

    public static CoverageResult score(Collection<String> preferences, Collection<String> itemTags) {
        Set<String> prefs = normalized(preferences);
        Set<String> items = normalized(itemTags);
        if (prefs.isEmpty()) {
            return new CoverageResult(List.of(), List.of(), 0, 0);
        }
        List<String> hits = new ArrayList<>();
        List<String> missed = new ArrayList<>();
        for (String preference : prefs) {
            if (items.contains(preference)) {
                hits.add(preference);
            } else {
                missed.add(preference);
            }
        }
        double coverage = (double) hits.size() / prefs.size();
        return new CoverageResult(List.copyOf(hits), List.copyOf(missed), coverage, prefs.size());
    }

    private static Set<String> normalized(Collection<String> values) {
        Set<String> result = new LinkedHashSet<>();
        if (values == null) {
            return result;
        }
        for (String value : values) {
            String normalized = NameUtil.normalize(value);
            if (!normalized.isEmpty()) {
                result.add(normalized);
            }
        }
        return result;
    }
}
