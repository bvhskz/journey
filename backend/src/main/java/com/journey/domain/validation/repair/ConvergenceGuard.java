package com.journey.domain.validation.repair;

import com.journey.domain.validation.model.DayPlan;
import com.journey.domain.validation.model.PlanItem;
import com.journey.domain.validation.model.TripInput;
import com.journey.domain.validation.util.TimeUtil;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;

/**
 * 收敛护栏：字典序接受/回滚与状态去重哈希。
 *
 * <p>接受条件为字典序严格变小：fail 数 → 未封顶惩罚和 → score。
 * 三者均不变（或变差）则回滚。
 *
 * <p>stateHash 规范（与 B-4.6 样本对齐）：
 * <ul>
 *   <li>字段与固定键序：{@code dayNo, orderNo, amapPoiId, requestedStartTime, transportMode}；</li>
 *   <li>items 按 {@code (dayNo, orderNo)} 升序；</li>
 *   <li>每项按固定键序生成无空格 JSON（null 保留为 null），整体包成 JSON 数组；</li>
 *   <li>UTF-8 字节取 SHA-256 小写 hex（64 位）；空数组即 {@code sha256("[]")}。</li>
 * </ul>
 */
public final class ConvergenceGuard {

    public static final List<String> STATE_HASH_KEYS = List.of(
            "dayNo", "orderNo", "amapPoiId", "requestedStartTime", "transportMode");

    /**
     * 字典序严格改善才接受：(failCount, weightedPenalty, -score) 严格变小。
     */
    public boolean accept(RepairMetrics before, RepairMetrics after) {
        if (before == null || after == null) {
            return false;
        }
        if (after.failCount() != before.failCount()) {
            return after.failCount() < before.failCount();
        }
        if (after.weightedPenalty() != before.weightedPenalty()) {
            return after.weightedPenalty() < before.weightedPenalty();
        }
        return after.score() > before.score();
    }

    /**
     * 状态哈希是否已出现过（命中即回滚并停止）。
     */
    public boolean isRepeated(Set<String> seenStateHashes, String stateHash) {
        return stateHash != null
                && seenStateHashes != null
                && seenStateHashes.contains(stateHash);
    }

    /**
     * 计算行程状态哈希；实现严格遵循与 B-4.6 对齐的规范 JSON 口径。
     */
    public static String stateHash(TripInput trip) {
        return sha256(canonicalJson(trip));
    }

    static String canonicalJson(TripInput trip) {
        List<StateItem> items = new ArrayList<>();
        if (trip != null && trip.days() != null) {
            for (DayPlan day : trip.days()) {
                if (day == null || day.items() == null) {
                    continue;
                }
                for (PlanItem item : day.items()) {
                    if (item == null) {
                        continue;
                    }
                    items.add(new StateItem(day.dayNo(), item));
                }
            }
        }
        items.sort(Comparator
                .comparing((StateItem entry) -> entry.dayNo,
                        Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(entry -> entry.item.orderNo(),
                        Comparator.nullsLast(Comparator.naturalOrder())));

        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            StateItem entry = items.get(i);
            PlanItem item = entry.item;
            sb.append('{');
            appendField(sb, "dayNo", entry.dayNo, true);
            appendField(sb, "orderNo", item.orderNo(), false);
            appendStringField(sb, "amapPoiId", item.amapPoiId(), false);
            appendStringField(sb, "requestedStartTime",
                    item.requestedStartTime() == null ? null : TimeUtil.formatHm(item.requestedStartTime()),
                    false);
            appendStringField(sb, "transportMode", item.transportMode(), false);
            sb.append('}');
        }
        sb.append(']');
        return sb.toString();
    }

    private static void appendField(StringBuilder sb, String key, Integer value, boolean first) {
        if (!first) {
            sb.append(',');
        }
        sb.append('"').append(key).append("\":");
        if (value == null) {
            sb.append("null");
        } else {
            sb.append(value);
        }
    }

    private static void appendStringField(StringBuilder sb, String key, String value, boolean first) {
        if (!first) {
            sb.append(',');
        }
        sb.append('"').append(key).append("\":");
        if (value == null) {
            sb.append("null");
        } else {
            appendJsonString(sb, value);
        }
    }

    private static void appendJsonString(StringBuilder sb, String value) {
        sb.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
    }

    private static String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(bytes);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 not available", ex);
        }
    }

    private record StateItem(Integer dayNo, PlanItem item) {
    }
}
