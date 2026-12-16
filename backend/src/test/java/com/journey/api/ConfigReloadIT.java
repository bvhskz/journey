package com.journey.api;

import com.journey.application.ConfigService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 配置热重载的<b>端到端</b>验证（PR #48 评审阻塞项 1 的验收核心）。
 *
 * <p>组长指出「AdminConfigResp 展示值与实际生效值不一致」，本条用真实文件 +
 * 真实 {@link ConfigService} 验证：
 * <ol>
 *   <li>改配置文件 → {@code reload()} → <b>configHash 变、生效值变</b></li>
 *   <li>写非法配置 → {@code reload()} <b>失败，旧配置与旧 hash 保留</b></li>
 *   <li>不进 reload 时改文件<b>不生效</b>（快照语义）</li>
 * </ol>
 *
 * <p>用 {@code @DynamicPropertySource} 把 {@code journey.config-file} 指向临时文件，
 * 走的是与生产完全相同的读取路径。
 */
@SpringBootTest
@ActiveProfiles("mysql-it")
class ConfigReloadIT {

    private static Path configFile;

    @DynamicPropertySource
    static void configPath(DynamicPropertyRegistry registry) throws IOException {
        configFile = Files.createTempFile("journey-reload-", ".yml");
        Files.writeString(configFile, """
                rules:
                  r2_1:
                    commute-deviation-min: 10
                  switches:
                    R1.1: false
                cache:
                  l1-ttl-minutes: 10
                """, StandardCharsets.UTF_8);
        registry.add("journey.config-file", () -> configFile.toString());
    }

    @Autowired
    private ConfigService configService;

    private String baselineHash;

    @BeforeEach
    void remember() {
        baselineHash = configService.configHash();
    }

    @AfterEach
    void restore() throws IOException {
        // 恢复初始文件并重载，避免污染其它用例
        Files.writeString(configFile, """
                rules:
                  r2_1:
                    commute-deviation-min: 10
                  switches:
                    R1.1: false
                cache:
                  l1-ttl-minutes: 10
                """, StandardCharsets.UTF_8);
        configService.reload();
    }

    // ------------------------------------------------------------ 生效

    @Test
    void reloadAppliesNewThresholdAndChangesHash() throws IOException {
        assertThat(configService.effective().commuteDeviationThreshold()).isEqualTo(10);

        Files.writeString(configFile, """
                rules:
                  r2_1:
                    commute-deviation-min: 25
                  switches:
                    R1.1: false
                cache:
                  l1-ttl-minutes: 10
                """, StandardCharsets.UTF_8);

        ConfigService.ReloadResult r = configService.reload();

        assertThat(r.changed()).isTrue();
        assertThat(r.configHash()).isNotEqualTo(baselineHash);
        assertThat(configService.effective().commuteDeviationThreshold())
                .as("下一次任务读到的必须是新阈值")
                .isEqualTo(25);
        assertThat(configService.configHash()).isEqualTo(r.configHash());
    }

    @Test
    void reloadAppliesNonEngineConfigValues() throws IOException {
        assertThat(configService.l1TtlMinutes()).isEqualTo(10);

        Files.writeString(configFile, """
                rules:
                  switches:
                    R1.1: false
                cache:
                  l1-ttl-minutes: 99
                validation:
                  idempotency-window-seconds: 25
                report:
                  score-cap-day: 5
                """, StandardCharsets.UTF_8);

        configService.reload();

        // 这些是「非 EngineConfig 字段」，组长特别指出它们之前没有消费点
        assertThat(configService.l1TtlMinutes()).isEqualTo(99);
        assertThat(configService.idempotencyWindowSeconds()).isEqualTo(25);
        assertThat(configService.scoreCapDay()).isEqualTo(5);
    }

    @Test
    void reloadAppliesSwitchChange() throws IOException {
        assertThat(configService.effective().ruleR31Enabled()).isTrue();

        Files.writeString(configFile, """
                rules:
                  switches:
                    R1.1: false
                    R3.1: false
                """, StandardCharsets.UTF_8);
        configService.reload();

        assertThat(configService.effective().ruleR31Enabled())
                .as("R3.1 必须能被配置关掉并生效")
                .isFalse();
    }

    @Test
    void changesAreNotVisibleWithoutReload() throws IOException {
        Files.writeString(configFile, """
                rules:
                  r2_1:
                    commute-deviation-min: 42
                  switches:
                    R1.1: false
                """, StandardCharsets.UTF_8);

        // 不调 reload：快照语义，仍用旧值
        assertThat(configService.effective().commuteDeviationThreshold())
                .as("未 reload 时不应看到文件改动")
                .isEqualTo(10);
        assertThat(configService.configHash()).isEqualTo(baselineHash);
    }

    // ------------------------------------------------------------ 失败保留

    @Test
    void invalidConfigKeepsOldHashAndValue() throws IOException {
        Files.writeString(configFile, """
                rules:
                  r2_1:
                    commute-deviation-min: 9999
                """, StandardCharsets.UTF_8);

        assertThatThrownBy(() -> configService.reload())
                .as("超范围必须让 reload 失败")
                .isInstanceOf(RuntimeException.class);

        assertThat(configService.configHash())
                .as("失败后旧 hash 必须保留")
                .isEqualTo(baselineHash);
        assertThat(configService.effective().commuteDeviationThreshold())
                .as("失败后旧值必须保留")
                .isEqualTo(10);
    }

    @Test
    void typeErrorFailsReloadInsteadOfSilentlyFallingBack() throws IOException {
        // 组长指出：原实现对类型错误静默回落默认值，等于没校验
        Files.writeString(configFile, """
                rules:
                  r1_1:
                    similarity-threshold: "abc"
                """, StandardCharsets.UTF_8);

        assertThatThrownBy(() -> configService.reload())
                .as("类型错误必须报错，不能静默回落")
                .isInstanceOf(RuntimeException.class);

        assertThat(configService.configHash()).isEqualTo(baselineHash);
    }

    @Test
    void invalidTransportModeRejected() throws IOException {
        Files.writeString(configFile, """
                scheduling:
                  transport-mode: FLYING
                """, StandardCharsets.UTF_8);

        assertThatThrownBy(() -> configService.reload())
                .as("交通方式必须是枚举三值之一")
                .isInstanceOf(RuntimeException.class);
    }

    @Test
    void invalidDayStartFormatRejected() throws IOException {
        Files.writeString(configFile, """
                scheduling:
                  default-day-start: "9:00"
                """, StandardCharsets.UTF_8);

        assertThatThrownBy(() -> configService.reload())
                .as("必须严格 HH:mm（两位小时）")
                .isInstanceOf(RuntimeException.class);
    }
}