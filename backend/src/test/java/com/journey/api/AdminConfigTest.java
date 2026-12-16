package com.journey.api;

import com.journey.api.dto.AdminConfigResp;
import com.journey.application.AdminService;
import com.journey.application.ConfigService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 管理配置端点（阶段五 5.3）。
 *
 * <p>用真实 Spring 上下文（不带 DB 相关的 IT 后缀也可跑——这里只碰配置与契约结构，
 * 不查库），验证：
 * <ul>
 *   <li>七组字段齐全、{@code rulesetVersion/configHash/loadedAt} 都有值</li>
 *   <li><b>脱敏</b>：不返回邀请码 / Key 原值，只给 {@code inviteConfigured}</li>
 *   <li>11 个开关全部返回，W1 默认 false、其余 true</li>
 *   <li>{@code reload()} 后 configHash 稳定（同配置同哈希）</li>
 *   <li>返回的阈值/上限/缓存值与 {@code ConfigService.effective()} 一致（不许「只展示不生效」）</li>
 * </ul>
 */
@SpringBootTest
@TestPropertySource(properties = {
        // 用假值验证「已配置」布尔，但绝不能泄漏出去。
        // 注意：键名必须与真实适配器同源（AMAP_KEY / LLM_API_KEY 环境变量），
        // 之前用 app.amap-key 导致「真实配了 Key 也显示 UNCONFIGURED」（PR #48 阻塞项 4）。
        "app.invite-code=test-invite-xyz",
        "AMAP_KEY=test-amap-key-abc",
        "LLM_API_KEY=test-llm-key-def"
})
class AdminConfigTest {

    @Autowired
    private AdminService adminService;
    @Autowired
    private ConfigService configService;

    @Test
    void exposesAllSevenGroups() {
        AdminConfigResp resp = adminService.currentConfig();

        assertThat(resp.rulesetVersion()).isNotBlank();
        assertThat(resp.configHash()).matches("[0-9a-f]{64}");
        assertThat(resp.loadedAt()).isNotNull();

        assertThat(resp.app()).isNotNull();
        assertThat(resp.rules()).isNotNull();
        assertThat(resp.scheduling()).isNotNull();
        assertThat(resp.validation()).isNotNull();
        assertThat(resp.cache()).isNotNull();
        assertThat(resp.external()).isNotNull();
        assertThat(resp.report()).isNotNull();
    }

    @Test
    void doesNotLeakAnySecret() {
        AdminConfigResp resp = adminService.currentConfig();
        String json = String.valueOf(resp);

        assertThat(json)
                .as("响应不得包含邀请码原值")
                .doesNotContain("test-invite-xyz");
        assertThat(json)
                .as("响应不得包含高德 Key 原值")
                .doesNotContain("test-amap-key-abc");
        assertThat(json)
                .as("响应不得包含大模型 Key 原值")
                .doesNotContain("test-llm-key-def");

        // 只暴露「是否已配置」
        assertThat(resp.app().inviteConfigured()).isTrue();
        assertThat(resp.external().amap().configured()).isTrue();
        assertThat(resp.external().llm().configured()).isTrue();
    }

    @Test
    void exposesAllElevenSwitches() {
        Map<String, Boolean> switches = adminService.currentConfig().rules().switches();

        assertThat(switches).containsOnlyKeys(
                "R1.1", "R1.2", "R2.1", "R2.2", "R2.3", "R2.4",
                "R3.1", "R3.2", "R4.1", "R4.2", "W1");
        assertThat(switches.get("W1"))
                .as("W1（LLM 文案增强）默认关闭")
                .isFalse();
        assertThat(switches.get("R1.1")).isTrue();
        assertThat(switches.get("R4.2")).isTrue();
        assertThat(switches.get("R2.3")).as("本地规则恒 true").isTrue();
        assertThat(switches.get("R2.4")).as("本地规则恒 true").isTrue();
    }

    @Test
    void returnedValuesMatchEffectiveConfig() {
        AdminConfigResp resp = adminService.currentConfig();
        var engine = configService.effective();

        // 「AdminConfigResp 返回的必须是实际生效值」
        assertThat(resp.rules().r1_1().similarityThreshold())
                .isEqualTo(engine.similarityThreshold());
        assertThat(resp.rules().r2_1().commuteDeviationMin())
                .isEqualTo(engine.commuteDeviationThreshold());
        assertThat(resp.rules().r3_1().detourThreshold())
                .isEqualTo(engine.detourThreshold());
        assertThat(resp.rules().r4_1().coverageThreshold())
                .isEqualTo(engine.coverageThreshold());
        assertThat(resp.rules().fallbackDurationMin())
                .isEqualTo(engine.fallbackDurationMin());
        assertThat(resp.rules().bufferMin()).isEqualTo(engine.defaultBufferMin());
        assertThat(resp.rules().maxItemsPerDay()).isEqualTo(engine.maxItemsPerDay());
        assertThat(resp.rules().maxDays()).isEqualTo(engine.maxDays());
        assertThat(resp.scheduling().defaultDayStart()).isEqualTo(engine.defaultDayStart());
        assertThat(resp.rules().paceBudgetHours().EASY() * 60)
                .isEqualTo(engine.easyBudgetMinutes());
    }

    @Test
    void reloadKeepsHashStableWhenConfigUnchanged() {
        String before = configService.configHash();
        ConfigService.ReloadResult result = adminService.reload();

        assertThat(result.configHash())
                .as("配置源未改动时，重载后哈希应保持一致")
                .isEqualTo(before);
        assertThat(result.changed()).isFalse();
    }

    @Test
    void hashSpecCoversAdjustableValues() {
        Map<String, Object> spec = configService.hashSpec();

        // 抽查七组的关键项都进哈希
        assertThat(spec).containsKeys(
                "r1_1.similarityThreshold",
                "r2_1.commuteDeviationMin",
                "r3_1.detourThreshold",
                "r4_1.coverageThreshold",
                "maxItemsPerDay",
                "maxDays",
                "switch.R1.1", "switch.R4.2", "switch.W1",
                "validation.maxRepairIterations",
                "validation.idempotencyWindowSeconds",
                "cache.l1TtlMinutes",
                "external.amap.timeoutSeconds",
                "report.scoreCapDay",
                "report.scoreCapTrip");
        // 邀请码/Key 是密钥，不参与哈希也不出现在 spec
        assertThat(spec).doesNotContainKeys("app.inviteCode", "app.amapKey", "app.llmKey");
    }

    @Test
    void ruleStatsRejectsInvalidRange() {
        // from 晚于 to → 40001（不查库就能触发，纯参数校验）
        assertThatThrownBy(() -> adminService.ruleStats(
                java.time.LocalDate.of(2026, 12, 20),
                java.time.LocalDate.of(2026, 12, 10),
                null))
                .isInstanceOf(com.journey.api.error.BizException.class)
                .extracting(e -> ((com.journey.api.error.BizException) e).getErrorCode())
                .isEqualTo(com.journey.api.error.ErrorCode.BAD_REQUEST);
    }
}