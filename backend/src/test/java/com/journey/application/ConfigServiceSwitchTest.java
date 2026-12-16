package com.journey.application;

import com.journey.domain.validation.engine.EngineConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 规则开关与 configHash（阶段三 3.4 起，阶段五 5.3 扩展为 11 个开关）。
 *
 * <p><b>语义（5.3 之后）</b>：开关优先级 YAML {@code rules.switches} &gt;
 * Spring {@code rules.switches}（{@link RuleProperties}）&gt; 默认值。
 * 因为出厂 {@code journey-default.yml} 里 9 个开关都写了显式值，
 * 用 {@link RuleProperties} 传值<b>会被 YAML 覆盖</b>——所以本测试改用
 * <b>临时 YAML 配置文件</b>验证开关，这才是真实使用路径。
 *
 * <p>核心断言：
 * <ul>
 *   <li>YAML 里关掉某开关 → {@code effective()} 对应字段 false，{@code configHash} 变化</li>
 *   <li>11 个开关全部出现在哈希里（R2.3/R2.4 恒定 true）</li>
 *   <li>配置项缺失时用默认（W1=false，其余 true）</li>
 * </ul>
 */
class ConfigServiceSwitchTest {

    private final ObjectMapper mapper = new ObjectMapper();

    /** 用临时 YAML 构造配置服务。 */
    private static DefaultConfigService withYaml(Path dir, String yaml) throws Exception {
        Path file = dir.resolve("journey.yml");
        Files.writeString(file, yaml, StandardCharsets.UTF_8);
        DefaultConfigService svc = new DefaultConfigService(
                new ObjectMapper(), new RuleProperties(), file.toString());
        // 手动构造不走 @PostConstruct，需显式初始化
        svc.init();
        return svc;
    }

    @Test
    void allDefaultSwitchesEnabledExceptW1(@TempDir Path dir) throws Exception {
        DefaultConfigService service = withYaml(dir, """
                rules:
                  switches:
                    R1.1: true
                    R1.2: true
                    R2.1: true
                    R2.2: true
                """);

        EngineConfig c = service.effective();
        assertThat(c.ruleR11Enabled()).isTrue();
        assertThat(c.ruleR12Enabled()).isTrue();
        assertThat(c.ruleR21Enabled()).isTrue();
        assertThat(c.ruleR22Enabled()).isTrue();
        assertThat(c.ruleW1Enabled())
                .as("W1（LLM 文案增强）默认关闭")
                .isFalse();
    }

    @Test
    void disabledSwitchReflectsInEffectiveConfig(@TempDir Path dir) throws Exception {
        DefaultConfigService service = withYaml(dir, """
                rules:
                  switches:
                    R1.1: false
                """);

        assertThat(service.effective().ruleR11Enabled()).isFalse();
        // 其余仍为默认 true
        assertThat(service.effective().ruleR12Enabled()).isTrue();
        assertThat(service.effective().ruleR21Enabled()).isTrue();
        assertThat(service.effective().ruleR22Enabled()).isTrue();
    }

    @Test
    void allFiveNewSwitchesAreParsedFromYaml(@TempDir Path dir) throws Exception {
        // 关键回归：R3.1 这类带点键名曾因属性源扁平化而解析失败（PR #48 阻塞项 2）
        DefaultConfigService service = withYaml(dir, """
                rules:
                  switches:
                    R3.1: false
                    R3.2: false
                    R4.1: false
                    R4.2: false
                    W1: true
                """);

        EngineConfig c = service.effective();
        assertThat(c.ruleR31Enabled()).as("R3.1 必须能被 YAML 关掉").isFalse();
        assertThat(c.ruleR32Enabled()).as("R3.2 必须能被 YAML 关掉").isFalse();
        assertThat(c.ruleR41Enabled()).as("R4.1 必须能被 YAML 关掉").isFalse();
        assertThat(c.ruleR42Enabled()).as("R4.2 必须能被 YAML 关掉").isFalse();
        assertThat(c.ruleW1Enabled()).as("W1 必须能被 YAML 打开").isTrue();
    }

    @Test
    void switchChangeChangesConfigHash(@TempDir Path dir) throws Exception {
        DefaultConfigService on = withYaml(dir, """
                rules:
                  switches:
                    R1.1: true
                """);
        String hashOn = on.configHash();

        Files.writeString(dir.resolve("journey.yml"), """
                rules:
                  switches:
                    R1.1: false
                """, StandardCharsets.UTF_8);
        DefaultConfigService off = new DefaultConfigService(
                new ObjectMapper(), new RuleProperties(),
                dir.resolve("journey.yml").toString());
        off.init();

        assertThat(off.configHash())
                .as("开关变化必须改变 configHash（幂等/可复现校验依赖它）")
                .isNotEqualTo(hashOn);
    }

    @Test
    void hashSpecCoversAllElevenSwitches(@TempDir Path dir) throws Exception {
        DefaultConfigService service = withYaml(dir, "rules:\n  switches:\n    R1.1: true\n");

        Map<String, Object> spec = service.hashSpec();
        for (String code : new String[]{"R1.1", "R1.2", "R2.1", "R2.2", "R2.3", "R2.4",
                "R3.1", "R3.2", "R4.1", "R4.2", "W1"}) {
            assertThat(spec)
                    .as("开关 %s 必须参与 configHash", code)
                    .containsKey("switch." + code);
        }
    }

    @Test
    void localRuleSwitchesAreAlwaysOn(@TempDir Path dir) throws Exception {
        // R2.3/R2.4 是阶段二本地规则，YAML 写了 false 也应被忽略
        DefaultConfigService service = withYaml(dir, """
                rules:
                  switches:
                    R2.3: false
                    R2.4: false
                """);

        Map<String, Object> spec = service.hashSpec();
        assertThat(spec.get("switch.R2.3")).as("R2.3 恒为 true").isEqualTo(true);
        assertThat(spec.get("switch.R2.4")).as("R2.4 恒为 true").isEqualTo(true);
    }

    @Test
    void missingSwitchFallsBackToDefault(@TempDir Path dir) throws Exception {
        DefaultConfigService service = withYaml(dir, "rules:\n  ruleset-version: 1.0.0\n");

        // 未写任何开关 → 用代码默认：R1.1-R4.2 true，W1 false
        EngineConfig c = service.effective();
        assertThat(c.ruleR11Enabled()).isTrue();
        assertThat(c.ruleR41Enabled()).isTrue();
        assertThat(c.ruleW1Enabled()).isFalse();
    }
}