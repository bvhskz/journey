package com.journey.application;

import com.journey.infra.entity.TripItemEntity;

/**
 * 行程项解析字段的补齐器。
 *
 * <p><b>阶段二 2.4 的职责边界</b>：本阶段只保证「每条 item 都有合法的 durationMin /
 * durationSource / environment」，采用固定兜底值（90 分钟 / fallback_rule / UNKNOWN）。
 * 真正的类别规则匹配（{@code ScheduleEngine.matchCategory}）属 A 的 2.5，
 * 在 2.7 接入时替换本类的实现，<b>不改调用方</b>——这就是预留的接缝。
 *
 * <p>兜底口径与《D-阶段一交接》§4 一致：未命中类别规则时取 90 分钟、环境 UNKNOWN、
 * {@code durationSource = fallback_rule}、{@code categoryRuleId = null}。
 */
public interface ItemResolver {

    /** 按名称/坐标补齐一个行程项的解析字段。 */
    void resolve(TripItemEntity item);

    /** 默认缓冲时长（分钟）。trip_item.buffer_min 为 NOT NULL，必须始终有值。 */
    int DEFAULT_BUFFER_MIN = 10;

    /** 兜底实现：固定 90 分钟 / fallback_rule / UNKNOWN。 */
    static ItemResolver fallback(long fallbackDurationMin, String fallbackDurationSource,
                                 String fallbackEnvironment, String rulesetVersion) {
        return item -> {
            item.setDurationMin((int) fallbackDurationMin);
            item.setDurationSource(fallbackDurationSource);
            item.setEnvironment(fallbackEnvironment);
            item.setEnvironmentSource(fallbackDurationSource);
            item.setCategoryRuleId(null);
            item.setRulesetVersion(rulesetVersion);
            // buffer_min 为 NOT NULL；未显式给出时用默认缓冲
            if (item.getBufferMin() == null) {
                item.setBufferMin(DEFAULT_BUFFER_MIN);
            }
        };
    }
}