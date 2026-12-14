package com.journey.domain.enums;

/**
 * 修正动作码，对应契约 {@code ActionCode}，按优先级从 1 到 7 排列。
 *
 * <p>M5 只自动执行 REPLACE_POI / MOVE_TO_OPEN / REOPTIMIZE_ROUTE / DELETE_ITEM 四类动作；
 * 其余动作仅生成建议，不写 accepted=true。
 */
public enum ActionCode {
    REPLACE_POI,
    MOVE_TO_OPEN,
    RESCHEDULE_BY_COMMUTE,
    REOPTIMIZE_ROUTE,
    DELETE_ITEM,
    ADD_PREFERENCE,
    SWAP_FOR_WEATHER
}
