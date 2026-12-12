package com.journey.application;

import com.journey.domain.validation.engine.EngineConfig;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 规则开关与 configHash 的关系（返修清单第 2 条）。
 *
 * <p>核心断言：
 * <ul>
 *   <li>{@code rules.switches} 关闭后 {@code effective()} 对应字段为 false</li>
 *   <li>开关状态改变时 {@code configHash} 必须不同（幂等校验能感知）</li>
 *   <li>配置项缺失时默认 true</li>
 * </ul>
 */
class ConfigServiceSwitchTest {

    private final ObjectMapper mapper = new ObjectMapper();

    /** 构造 RuleProperties（无开关）。 */
    private static RuleProperties props() {
        return propsOf(Map.of());
    }

    /** 构造 RuleProperties（单个开关）。 */
    private static RuleProperties props(String code, boolean enabled) {
        return propsOf(Map.of(code, enabled));
    }

    private static RuleProperties propsOf(Map<String, Boolean> switches) {
        RuleProperties p = new RuleProperties();
        p.setSwitches(new java.util.HashMap<>(switches));
        return p;
    }

    @Test
    void defaultsAllSwitchesEnabledWhenConfigMissing() {
        DefaultConfigService service = new DefaultConfigService(mapper, props());

        EngineConfig c = service.effective();
        assertThat(c.ruleR11Enabled()).isTrue();
        assertThat(c.ruleR12Enabled()).isTrue();
        assertThat(c.ruleR21Enabled()).isTrue();
        assertThat(c.ruleR22Enabled()).isTrue();
    }

    @Test
    void disabledSwitchReflectsInEffectiveConfig() {
        DefaultConfigService service = new DefaultConfigService(mapper, props("R1.1", false));

        assertThat(service.effective().ruleR11Enabled()).isFalse();
        // 其余仍为 true
        assertThat(service.effective().ruleR12Enabled()).isTrue();
        assertThat(service.effective().ruleR21Enabled()).isTrue();
        assertThat(service.effective().ruleR22Enabled()).isTrue();
    }

    @Test
    void nullSwitchValueFallsBackToTrue() {
        // Map.of 不接受 null 值，这里用 HashMap 模拟「配置项存在但值为 null」
        Map<String, Boolean> switches = new java.util.HashMap<>();
        switches.put("R2.1", null);
        DefaultConfigService service = new DefaultConfigService(mapper, propsOf(switches));

        assertThat(service.effective().ruleR21Enabled()).isTrue();
    }

    @Test
    void configHashDiffersWhenSwitchToggled() {
        DefaultConfigService allOn = new DefaultConfigService(mapper, props());
        DefaultConfigService r11Off = new DefaultConfigService(mapper, props("R1.1", false));

        assertThat(r11Off.configHash())
                .as("开关关闭后 configHash 必须变化，否则幂等校验感知不到配置变更")
                .isNotEqualTo(allOn.configHash());
        assertThat(r11Off.configHash()).hasSize(64);
    }

    @Test
    void configHashStableForSameSwitches() {
        DefaultConfigService a = new DefaultConfigService(mapper, props("R2.2", false));
        DefaultConfigService b = new DefaultConfigService(mapper, props("R2.2", false));

        assertThat(a.configHash()).isEqualTo(b.configHash());
    }

    @Test
    void thresholdsMatchDetailedDesign() {
        DefaultConfigService service = new DefaultConfigService(mapper, props());

        // 详设 3.2.5 / 3.3.5
        assertThat(service.similarityThreshold()).isEqualTo(0.6);
        assertThat(service.commuteDeviationThreshold()).isEqualTo(10);
    }

    @Test
    void ruleEnabledReadsFromEffectiveConfig() {
        DefaultConfigService service = new DefaultConfigService(mapper, props("R1.2", false));

        assertThat(service.ruleEnabled("R1.2")).isFalse();
        assertThat(service.ruleEnabled("R1.1")).isTrue();
        // 阶段二六条本地规则不受开关影响
        assertThat(service.ruleEnabled("R2.3")).isTrue();
    }
}
