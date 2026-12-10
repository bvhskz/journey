package com.journey.application;

import java.util.Locale;

/**
 * 名称与主键规范化工具（规则数据加载共用）。
 *
 * <p>从 {@code JpaRuleDataProvider} 抽出，供 {@code CommuteFixture} 等复用，避免跨类静态依赖。
 */
final class PoiKeys {

    /** fixture 中按名称索引时的前缀，与 B 的约定一致。 */
    static final String NAME_PREFIX = "name:";

    private PoiKeys() {
    }

    /**
     * 名称规范化：去空白、全角括号转半角、去括号内容、小写。
     *
     * <p>用于「知识库按名称兜底匹配」与「fixture 退名称键」两处，必须口径一致。
     */
    static String normalizeName(String name) {
        if (name == null || name.isBlank()) {
            return "";
        }
        String value = name.trim().replace('（', '(').replace('）', ')');
        int idx = value.indexOf('(');
        if (idx > 0) {
            value = value.substring(0, idx);
        }
        return value.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
    }

    /**
     * POI 键：优先 {@code amapPoiId}，缺失退 {@code name:<规范化名称>}，都没有返回 null。
     */
    static String keyOf(String amapPoiId, String poiName) {
        if (amapPoiId != null && !amapPoiId.isBlank()) {
            return amapPoiId.trim();
        }
        String normalized = normalizeName(poiName);
        return normalized.isEmpty() ? null : NAME_PREFIX + normalized;
    }
}