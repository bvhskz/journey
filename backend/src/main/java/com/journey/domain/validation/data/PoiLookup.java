package com.journey.domain.validation.data;

import com.journey.domain.enums.UnknownReason;
import com.journey.domain.map.PoiCandidate;

import java.util.List;
import java.util.Objects;

/**
 * 单项 POI 检索结果（R1.1 / R1.2 的数据输入）。
 *
 * <p>三种状态必须区分：
 * <ul>
 *   <li>{@link #unsupported()}：数据源未接入检索（阶段二本地夹具），规则不产出 R1 发现；</li>
 *   <li>{@link #found(List)}：检索成功，列表可为空（空列表表示确实没有匹配）；</li>
 *   <li>{@link #failed(UnknownReason)}：外部失败，规则记 unknown 并带原因码。</li>
 * </ul>
 * 禁止用空列表冒充外部失败。
 */
public record PoiLookup(
        List<PoiCandidate> candidates,
        UnknownReason failure,
        boolean supported
) {

    public PoiLookup {
        candidates = candidates == null ? List.of() : List.copyOf(candidates);
    }

    public static PoiLookup unsupported() {
        return new PoiLookup(List.of(), null, false);
    }

    public static PoiLookup found(List<PoiCandidate> candidates) {
        return new PoiLookup(candidates, null, true);
    }

    public static PoiLookup failed(UnknownReason reason) {
        return new PoiLookup(List.of(), Objects.requireNonNull(reason, "reason"), true);
    }

    public boolean failed() {
        return failure != null;
    }
}
