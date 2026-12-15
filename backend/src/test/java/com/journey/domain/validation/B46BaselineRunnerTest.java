package com.journey.domain.validation;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * B-4.6 补修-2：真实引擎离线实跑的 JUnit 壳。
 *
 * <p>在 CI 中以真实验证/修正引擎跑 C02-C05，输出完整基线与轨迹（见 surefire 日志），
 * 并断言 4 个场景都产出合法 outcome（status ∈ {CONVERGED, NOT_CONVERGED}，有轨迹）。
 * 数字与 {@code docs/b-handover/B-4.6-演示基线口径.md} 交叉核对。
 * 无网络、无 Key、无 DB。
 */
class B46BaselineRunnerTest {

    @Test
    void realEngineRunsOfflineOnViolationScenarios() throws Exception {
        Path repo = Path.of("").toAbsolutePath();
        if (!Files.isRegularFile(repo.resolve("data/violation_samples.json"))) {
            repo = repo.getParent(); // 从 backend/ 目录运行时回退到仓库根
        }
        Map<String, String> summaries = B46BaselineRunner.runAll(repo);

        assertThat(summaries).containsOnlyKeys(
                "C02_CLOSED_MONDAY", "C03_LUNCH_SEGMENT",
                "C04_LAST_ENTRY", "C05_DAYSPAN_FAIL");
        for (Map.Entry<String, String> e : summaries.entrySet()) {
            assertThat(e.getValue())
                    .as("%s 必须含真实引擎产出的 baseline/final/status", e.getKey())
                    .contains("baseline=", "final=", "status=", "iterations=");
            assertThat(e.getValue()).containsAnyOf("CONVERGED", "NOT_CONVERGED");
        }
    }
}
