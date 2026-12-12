package com.journey.application;

import com.journey.domain.validation.engine.EngineConfig;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

/**
 * 规则配置与哈希的<b>单一来源</b>（阶段三 3.4 §6）。
 *
 * <p>此前 {@code RuleSetOrchestrator} 自己拼 configHash，阶段三新增 R1.1/R2.1 阈值与规则开关后
 * 会与 A 的 3.5 产生「两套哈希」。现在统一由本类计算：
 * <ul>
 *   <li>{@link #rulesetVersion()}：规则集版本，默认 {@code 1.0.0}，升版需与 A 确认</li>
 *   <li>{@link #configHash()}：全部可调参数的规范 JSON 的 SHA-256（64 hex，不含时间戳）</li>
 *   <li>{@link #effective()}：本次生效的配置快照，{@code RuleSetOrchestrator} 构造引擎时使用</li>
 * </ul>
 *
 * <p><b>参与哈希的字段全集见 {@link #hashSpec()}</b>；新增可调参数必须同时加进该方法，
 * 否则改参数不会改变 configHash，幂等/可复现校验会失效。
 */
public interface ConfigService {

    /** 规则集版本。 */
    String rulesetVersion();

    /** 配置哈希：规范 JSON 的 SHA-256，64 位小写十六进制。 */
    String configHash();

    /** 生效配置，供 {@code ValidationEngine} 构造。 */
    EngineConfig effective();

    /**
     * 参与 configHash 的字段全集。
     *
     * <p>默认实现基于 {@link #effective()} 生成；测试可覆写以固定哈希。
     * 用 {@link TreeMap} 保证键序稳定，避免序列化顺序影响哈希。
     */
    default Map<String, Object> hashSpec() {
        EngineConfig c = effective();
        Map<String, Object> spec = new TreeMap<>();
        // 阶段二既有字段
        spec.put("rulesetVersion", c.rulesetVersion());
        spec.put("easyBudgetMinutes", c.easyBudgetMinutes());
        spec.put("standardBudgetMinutes", c.standardBudgetMinutes());
        spec.put("compactBudgetMinutes", c.compactBudgetMinutes());
        spec.put("defaultBufferMin", c.defaultBufferMin());
        spec.put("fallbackDurationMin", c.fallbackDurationMin());
        spec.put("detourThreshold", c.detourThreshold());
        spec.put("coverageThreshold", c.coverageThreshold());
        // 阶段三新增：R1.1 相似度阈值、R2.1 偏差阈值、四个规则开关
        spec.put("similarityThreshold", similarityThreshold());
        spec.put("commuteDeviationThreshold", commuteDeviationThreshold());
        spec.put("ruleR1_1Enabled", ruleEnabled("R1.1"));
        spec.put("ruleR1_2Enabled", ruleEnabled("R1.2"));
        spec.put("ruleR2_1Enabled", ruleEnabled("R2.1"));
        spec.put("ruleR2_2Enabled", ruleEnabled("R2.2"));
        return spec;
    }

    // ------------------------------------------------------------ 阶段三新增配置

    /**
     * R1.1 相似度阈值（0–1）。详设 3.2.5 与本阶段验收口径：<b>0.6</b>（初始值，待标定）。
     *
     * <p>语义：候选 POI 的<b>最高相似度低于该值</b>时判 R1.1 fail（疑似虚构），
     * 不是「高于该值判重复」。
     */
    default double similarityThreshold() {
        return effective().similarityThreshold();
    }

    /**
     * R2.1 通勤偏差阈值（分钟）。详设 3.3.5 与本阶段口径：<b>10 分钟</b>。
     */
    default int commuteDeviationThreshold() {
        return effective().commuteDeviationThreshold();
    }

    /**
     * 规则开关。
     *
     * <p>阶段三新增的四条联网/相似度规则默认开启；关闭后对应 finding 不产出。
     */
    default boolean ruleEnabled(String ruleCode) {
        EngineConfig c = effective();
        return switch (ruleCode == null ? "" : ruleCode) {
            case "R1.1" -> c.ruleR11Enabled();
            case "R1.2" -> c.ruleR12Enabled();
            case "R2.1" -> c.ruleR21Enabled();
            case "R2.2" -> c.ruleR22Enabled();
            // 阶段二的六条本地规则始终开启
            default -> true;
        };
    }

    /** 供日志/诊断：可读的配置摘要。 */
    default Map<String, Object> describe() {
        Map<String, Object> map = new LinkedHashMap<>(hashSpec());
        map.put("configHash", configHash());
        return map;
    }
}