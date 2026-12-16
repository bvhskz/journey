package com.journey.api;

import com.journey.application.ConfigService;
import com.journey.application.ScoringPolicyProvider;
import com.journey.domain.enums.FindingLevel;
import com.journey.domain.enums.RuleCode;
import com.journey.domain.llm.LlmService;
import com.journey.domain.validation.data.RuleDataProvider;
import com.journey.domain.validation.model.Finding;
import com.journey.domain.validation.model.ItemRef;
import com.journey.domain.validation.model.TripInput;
import com.journey.domain.validation.repair.RepairEngine;
import com.journey.domain.validation.repair.RepairOutcome;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * <b>真实 Spring 上下文</b>下验证「配置真的生效」（PR #48 二次复审阻塞项 1/2）。
 *
 * <p>上一轮的测试漏洞：{@code ConfigServiceSwitchTest} 用<b>手工构造</b>的
 * {@code DefaultConfigService} + 空 {@code RuleProperties} 验证，绕过了
 * {@code application.yml} 对 {@code rules.switches} 的覆盖，所以「生产上关不掉开关」没被发现。
 *
 * <p>本类走完整 Spring 启动 + 真实 {@code journey.config-file}，断言：
 * <ol>
 *   <li>YAML 把 R1.1 关成 false → {@code effective().ruleR11Enabled()} 真的为 false</li>
 *   <li>开关变化导致 {@code configHash} 变化</li>
 *   <li>评分封顶 reload 后对<b>下一次</b>取用生效（{@code scoringPolicyNow()} 读到新值）</li>
 *   <li>缓存 TTL 与 admin 展示值一致</li>
 * </ol>
 */
@SpringBootTest
@ActiveProfiles("mysql-it")
class ConfigEffectiveInContextIT {

    private static Path configFile;

    @DynamicPropertySource
    static void configPath(DynamicPropertyRegistry registry) throws IOException {
        configFile = Files.createTempFile("journey-effective-", ".yml");
        Files.writeString(configFile, BASE, StandardCharsets.UTF_8);
        registry.add("journey.config-file", () -> configFile.toString());
    }

    /** 基线：R1.1 显式关闭（application.yml 已不声明 switches，这里能真正生效）。 */
    private static final String BASE = """
            rules:
              r2_1:
                commute-deviation-min: 10
              switches:
                R1.1: false
            report:
              score-cap-day: 2
              score-cap-trip: 1
            """;

    @Autowired
    private ConfigService configService;

    @Autowired
    private ScoringPolicyProvider scoringPolicyProvider;

    @Autowired
    private LlmService llmService;

    @AfterEach
    void restore() throws IOException {
        Files.writeString(configFile, BASE, StandardCharsets.UTF_8);
        configService.reload();
    }

    // ------------------------------------------------------------ 开关真生效

    @Test
    void yamlSwitchActuallyDisablesRuleInSpringContext() {
        assertThat(configService.effective().ruleR11Enabled())
                .as("YAML 写 R1.1: false 必须在真实 Spring 上下文里生效"
                        + "（上一版被 application.yml 的 true 覆盖）")
                .isFalse();
        assertThat(configService.effective().ruleR12Enabled())
                .as("没写的开关用默认 true")
                .isTrue();
    }

    @Test
    void yamlSwitchChangeChangesConfigHash() throws IOException {
        String before = configService.configHash();

        Files.writeString(configFile, BASE.replace("R1.1: false", "R1.1: true"),
                StandardCharsets.UTF_8);
        ConfigService.ReloadResult result = configService.reload();

        assertThat(result.changed()).isTrue();
        assertThat(result.configHash()).isNotEqualTo(before);
        assertThat(configService.effective().ruleR11Enabled()).isTrue();
    }

    @Test
    void disablingR31InYamlTakesEffect() throws IOException {
        Files.writeString(configFile, """
                rules:
                  switches:
                    R1.1: false
                    R3.1: false
                """, StandardCharsets.UTF_8);
        configService.reload();

        assertThat(configService.effective().ruleR31Enabled())
                .as("带点键名 R3.1 在真实上下文里也必须能关")
                .isFalse();
    }

    @Test
    void disablingR23AndR24InYamlTakesEffect() throws IOException {
        String before = configService.configHash();
        Files.writeString(configFile, """
                rules:
                  switches:
                    R2.3: false
                    R2.4: false
                """, StandardCharsets.UTF_8);
        configService.reload();

        assertThat(configService.effective().ruleR23Enabled()).isFalse();
        assertThat(configService.effective().ruleR24Enabled()).isFalse();
        assertThat(configService.configHash()).isNotEqualTo(before);
    }

    // ------------------------------------------------------------ LLM 配置热生效

    @Test
    void llmTimeoutAndFallbackTemplateFollowConfigAfterReload() throws IOException {
        Files.writeString(configFile, BASE + """
                external:
                  llm:
                    timeout-seconds: 12
                    fallback-template: false
                """, StandardCharsets.UTF_8);
        configService.reload();

        assertThat(configService.llmTimeoutSeconds()).isEqualTo(12);
        assertThat(configService.llmFallbackTemplate()).isFalse();
        assertThat(llmService.timeout().toSeconds())
                .as("适配器 timeout() 每次读当前配置，reload 后立即生效")
                .isEqualTo(12);
    }

    // ------------------------------------------------------------ 评分封顶热生效

    @Test
    void scoringCapsFollowConfigAfterReload() throws IOException {
        // 同规则同日 4 条 WARN（每条扣 12）：
        //   cap=2 → 只计 2 条 = 24 分惩罚
        //   cap=4 → 计 4 条     = 48 分惩罚
        List<Finding> fourWarns = List.of(
                warnFinding(1), warnFinding(2), warnFinding(3), warnFinding(4));

        assertThat(scoringPolicyProvider.scoringPolicyNow().metrics(fourWarns).cappedPenalty())
                .as("初始 score-cap-day = 2，只计前 2 条")
                .isEqualTo(24);

        Files.writeString(configFile, BASE.replace("score-cap-day: 2", "score-cap-day: 5"),
                StandardCharsets.UTF_8);
        configService.reload();

        assertThat(scoringPolicyProvider.scoringPolicyNow().metrics(fourWarns).cappedPenalty())
                .as("reload 后下一次取用必须读到新封顶（上一版注入的是启动期单例，永远不变）")
                .isEqualTo(48);
    }

    @Test
    void scoringCapsAffectRepairEngineAfterReload() throws IOException {
        List<Finding> fourWarns = List.of(
                warnFinding(1), warnFinding(2), warnFinding(3), warnFinding(4));

        RepairOutcome before = repairOutcomeFor(fourWarns);
        assertThat(before.finalMetrics().cappedPenalty())
                .as("初始 score-cap-day=2：修正引擎也应按 2/1 封顶")
                .isEqualTo(24);

        Files.writeString(configFile, BASE.replace("score-cap-day: 2", "score-cap-day: 5"),
                StandardCharsets.UTF_8);
        configService.reload();

        RepairOutcome after = repairOutcomeFor(fourWarns);
        assertThat(after.finalMetrics().cappedPenalty())
                .as("reload 后修正引擎必须使用新封顶（4 条 WARN 全部计分）")
                .isEqualTo(48);
        assertThat(after.finalFindings()).noneMatch(f -> Boolean.TRUE.equals(f.capped()));
    }

    private RepairOutcome repairOutcomeFor(List<Finding> findings) {
        RepairEngine engine = new RepairEngine(
                configService.effective(), mock(RuleDataProvider.class),
                it -> List.of(), 3, scoringPolicyProvider.scoringPolicyNow());
        return engine.repair(mock(TripInput.class), findings);
    }

    // ------------------------------------------------------------ 缓存与 admin 一致

    @Test
    void cacheTtlDefaultsMatchExistingBehaviour() {
        assertThat(configService.l1TtlMinutes())
                .as("默认必须等于 application.yml 的 60，不能擅自改成 10")
                .isEqualTo(60);
        assertThat(configService.l1MaxSize()).isEqualTo(2000);
        assertThat(configService.negativeTtlMinutes()).isEqualTo(30);
    }

    // ------------------------------------------------------------ fixture

    /** 同一天、同规则、不同项目的 WARN，每条扣 12 分。 */
    private static Finding warnFinding(int orderNo) {
        return new Finding(
                new ItemRef(1, orderNo),
                RuleCode.R2_3,
                "1.0.0",
                FindingLevel.WARN,
                Map.of(),
                null,
                12,
                false,
                null);
    }
}