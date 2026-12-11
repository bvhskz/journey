package com.journey.domain.enums;

/**
 * 外部数据源失败时的 unknown 原因码（阶段三联网规则）。
 *
 * <p>由 {@code MapServiceException} 携带，规则写入 {@code Finding.evidence} 的
 * {@code unknownReason} 键。unknown 不计 pass、不计分、不阻止任务完成，但报告必须
 * 显示数量与原因。
 *
 * <p>取值口径：
 * <ul>
 *   <li>{@link #AMAP_TIMEOUT}：高德调用超时、连接失败或返回不可解析（共 3 次尝试后）</li>
 *   <li>{@link #AMAP_QUOTA}：高德日配额耗尽</li>
 *   <li>{@link #RATE_LIMITED}：服务端 3QPS / IP / 全局限流，含高德 429</li>
 * </ul>
 */
public enum UnknownReason {

    AMAP_TIMEOUT,
    AMAP_QUOTA,
    RATE_LIMITED
}
