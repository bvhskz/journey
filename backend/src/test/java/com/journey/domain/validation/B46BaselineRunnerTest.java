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
 * 并断言 4 个场景的基线/最终指标、状态、轮数与逐轮轨迹（含 reason）精确等于
 * {@code docs/b-handover/B-4.6-演示基线口径.md} 的数字，防止引擎改动导致文档漂移。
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

        // 与 docs/b-handover/B-4.6-演示基线口径.md §3-§6 精确一致（漂移即失败）
        Map<String, String> expected = Map.of(
                "C02_CLOSED_MONDAY",
                "case=C02_CLOSED_MONDAY date=2026-12-14 "
                        + "baseline={fail=1,wp=12,capped=12,score=88} "
                        + "final={fail=1,wp=12,capped=12,score=88} "
                        + "status=NOT_CONVERGED stop=NO_ACTION iterations=1 traceSize=1 "
                        + "trace=[1|MOVE_TO_OPEN|d1#1|1->1|12->12|88->88|false|"
                        + "无法移入开放时段或与相邻日交换，降级为建议]",
                "C03_LUNCH_SEGMENT",
                "case=C03_LUNCH_SEGMENT date=2026-12-15 "
                        + "baseline={fail=1,wp=12,capped=12,score=88} "
                        + "final={fail=0,wp=0,capped=0,score=100} "
                        + "status=CONVERGED stop=failCount=0 iterations=1 traceSize=1 "
                        + "trace=[1|MOVE_TO_OPEN|d1#1|1->0|12->0|88->100|true|移至 15:00 开放段]",
                "C04_LAST_ENTRY",
                "case=C04_LAST_ENTRY date=2026-12-13 "
                        + "baseline={fail=2,wp=22,capped=22,score=78} "
                        + "final={fail=2,wp=22,capped=22,score=78} "
                        + "status=NOT_CONVERGED stop=NO_ACTION iterations=1 traceSize=2 "
                        + "trace=[1|MOVE_TO_OPEN|d1#1|2->2|22->22|78->78|false|"
                        + "无法移入开放时段或与相邻日交换，降级为建议;"
                        + "1|DELETE_ITEM|d1#0|2->2|22->22|78->78|false|"
                        + "删除后当天将少于 1 项，降级为建议]",
                "C05_DAYSPAN_FAIL",
                "case=C05_DAYSPAN_FAIL date=2026-12-12 "
                        + "baseline={fail=1,wp=10,capped=10,score=90} "
                        + "final={fail=0,wp=0,capped=0,score=100} "
                        + "status=CONVERGED stop=failCount=0 iterations=1 traceSize=1 "
                        + "trace=[1|DELETE_ITEM|d1#1|1->0|10->0|90->100|true|"
                        + "删除 陈家祠（非固定·非必去）]"
        );
        assertThat(summaries).containsExactlyInAnyOrderEntriesOf(expected);

        // runner 数据口径：类别规则完整读 V2 种子（7 条），闭馆日读 knowledge closed_dates_json
        assertThat(B46BaselineRunner.categoryRuleCount()).isEqualTo(7);
        assertThat(B46BaselineRunner.closedDatesOf("B00140UHIZ")).hasSize(4);
    }
}
