package com.journey.application;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

/**
 * 规则配置属性，绑定 {@code application.yml} 的 {@code rules.*}。
 *
 * <p>用 {@code @ConfigurationProperties} 而非 {@code @Value}：
 * {@code @Value} 无法把配置绑定到 {@code Map}，缺省值也无法表达「配置项缺失」。
 * 这里配置项缺失时 Map 为空，由 {@link DefaultConfigService#switchOf} 兜底为 true。
 */
@Component
@ConfigurationProperties(prefix = "rules")
public class RuleProperties {

    /** 规则开关：键为规则码（R1.1 等），值为是否启用。配置缺失即视为启用。 */
    private Map<String, Boolean> switches = new HashMap<>();

    public Map<String, Boolean> getSwitches() {
        return switches;
    }

    public void setSwitches(Map<String, Boolean> switches) {
        this.switches = switches == null ? new HashMap<>() : switches;
    }
}