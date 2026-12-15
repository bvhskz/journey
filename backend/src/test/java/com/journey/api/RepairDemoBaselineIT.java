package com.journey.api;

import com.journey.api.dto.JobAcceptedDto;
import com.journey.api.dto.ReportDto;
import com.journey.api.dto.RepairTraceDto;
import com.journey.application.RepairJobService;
import com.journey.application.ReportAppService;
import com.journey.application.TripAppService;
import com.journey.application.TripItemAppService;
import com.journey.application.ValidationJobService;
import com.journey.domain.enums.JobStatus;
import com.journey.domain.enums.RuleCode;
import com.journey.domain.enums.RunStatus;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * B-4.6 演示基线 C03 的真实 API 链路交叉核对（4.8 任务书 §2 最后一条）。
 *
 * <p><b>核对目标</b>：{@code docs/b-handover/B-4.6-演示基线口径.md} 声称的主演示场景
 * 在<b>真实 validate → repair → report 链路</b>下产出相同数字。B 的文档当时是本地引擎
 * 实跑（DB 链路尚未就绪），4.8 用真实 run 核对，偏差以真实 run 为准。
 *
 * <p><b>C03 场景</b>：石室圣心大教堂 {@code B00140UHIZ}，请求时刻 <b>12:30</b>。
 * 该 POI 每天 {@code 09:00-11:00} + {@code 15:00-17:00}（午休断档），
 * 12:30 落在断档内、无法整段落入同一开放段 → <b>R2.3 FAIL（penalty=12）</b>。
 *
 * <p><b>B 文档预期</b>（§3–§5）：
 * <table>
 *   <tr><th>项</th><th>值</th></tr>
 *   <tr><td>基线 fail / weightedPenalty / cappedPenalty / score</td><td>1 / 12 / 12 / <b>88</b></td></tr>
 *   <tr><td>轨迹</td><td>1 轮 {@code MOVE_TO_OPEN}，d1#1，fail 1→0，wp 12→0，score 88→100，accepted=true</td></tr>
 *   <tr><td>结果</td><td>score <b>100</b>，status <b>CONVERGED</b>，iterations <b>1</b>，stopReason {@code failCount=0}</td></tr>
 * </table>
 */
@SpringBootTest
@ActiveProfiles("mysql-it")
@TestPropertySource(properties = {
        // 演示基线走本地快照 provider：关闭联网规则，与 B-4.6 §2 的「离线、确定性、无 Key」一致
        "rules.switches.R1.1=false",
        "rules.switches.R1.2=false",
        "rules.switches.R2.1=false",
        "rules.switches.R2.2=false"
})
class RepairDemoBaselineIT {

    /** C03 场景 POI：石室圣心大教堂（09:00-11:00 + 15:00-17:00，午休断档）。 */
    private static final String SHISHI_POI_ID = "B00140UHIZ";
    private static final String SHISHI_POI_NAME = "石室圣心大教堂";
    /** 落在午休断档内的请求时刻。 */
    private static final String LUNCH_GAP_TIME = "12:30";

    @Autowired
    private TripAppService tripAppService;
    @Autowired
    private TripItemAppService tripItemAppService;
    @Autowired
    private ValidationJobService validationJobService;
    @Autowired
    private RepairJobService repairJobService;
    @Autowired
    private ReportAppService reportAppService;
    @Autowired
    private JdbcTemplate jdbc;

    /**
     * 主场景 C03：基线 88 → 修正 100，1 轮 MOVE_TO_OPEN，CONVERGED。
     *
     * <p>逐项核对 B-4.6 §3/§4/§5 的数字，任何偏差都以真实 run 为准并同步给 B/C。
     */
    @Test
    void c03BaselineMatchesB46Document() throws Exception {
        Long tripId = createC03Trip();
        Long baselineRunId = runValidationAndGetRunId(tripId);

        ReportDto baseline = reportAppService.getReport(tripId, baselineRunId);
        System.out.println("=== DEBUG baselineRunId=" + baselineRunId
                + " score=" + baseline.score()
                + " findings=" + baseline.findings().stream()
                        .map(f -> f.ruleCode() + ":" + f.level() + ":" + f.penalty()).toList());

        // ---------- §3 基线指标 ----------
        int failCount = countFails(baseline);
        assertThat(failCount)
                .as("C03 基线 failCount（B-4.6 §3 期望 1）")
                .isEqualTo(1);
        assertThat(baseline.score())
                .as("C03 基线 score（B-4.6 §3 期望 88）")
                .isEqualTo(88);
        assertThat(baseline.status())
                .as("有 fail → NOT_CONVERGED")
                .isEqualTo(RunStatus.NOT_CONVERGED);

        // 基线必须是 R2.3 FAIL、penalty=12
        //
        // 注意：FindingDto.ruleCode() 是 RuleCode 枚举，契约值是 getCode()（"R2.3"）；
        // String.valueOf(枚举) 得到的是常量名 "R2_3"，永远匹配不上。
        var r23Fail = baseline.findings().stream()
                .filter(f -> f.ruleCode() == RuleCode.R2_3)
                .filter(f -> "FAIL".equals(String.valueOf(f.level())))
                .findFirst();
        assertThat(r23Fail)
                .as("C03 基线必须产出 R2.3 FAIL（石室圣心 12:30 落在午休断档）")
                .isPresent();
        assertThat(r23Fail.get().penalty())
                .as("R2.3 单次扣分（B-4.6 §3 期望 12）")
                .isEqualTo(12);

        // ---------- 修正 ----------
        JobAcceptedDto accepted = repairJobService.submit(tripId, baselineRunId);
        Long repairedRunId = awaitRepairDone(accepted.jobId());

        ReportDto repaired = reportAppService.getReport(tripId, repairedRunId);

        // ---------- §5 最终结果 ----------
        assertThat(repaired.score())
                .as("C03 收敛分（B-4.6 §5 期望 100）")
                .isEqualTo(100);
        assertThat(repaired.status())
                .as("C03 状态（B-4.6 §5 期望 CONVERGED）")
                .isEqualTo(RunStatus.CONVERGED);
        assertThat(repaired.iterations())
                .as("C03 迭代轮数（B-4.6 §5 期望 1）")
                .isEqualTo(1);
        assertThat(countFails(repaired))
                .as("修正后不应再有 FAIL")
                .isZero();

        // ---------- §4 每轮轨迹 ----------
        assertThat(repaired.repairTrace())
                .as("C03 应只有 1 轮轨迹")
                .hasSize(1);

        RepairTraceDto trace = repaired.repairTrace().get(0);
        assertThat(trace.iteration()).isEqualTo(1);
        assertThat(trace.actionCode().name()).isEqualTo("MOVE_TO_OPEN");
        assertThat(trace.targetItem()).as("targetItem 应是 d1#1").isNotNull();
        assertThat(trace.targetItem().dayNo()).isEqualTo(1);
        assertThat(trace.targetItem().orderNo()).isEqualTo(1);
        assertThat(trace.failCountBefore()).as("fail 1 → 0").isEqualTo(1);
        assertThat(trace.failCountAfter()).as("fail 1 → 0").isZero();
        assertThat(trace.weightedPenaltyBefore()).as("wp 12 → 0").isEqualByComparingTo("12");
        assertThat(trace.weightedPenaltyAfter()).as("wp 12 → 0").isEqualByComparingTo("0");
        assertThat(trace.scoreBefore()).as("score 88 → 100").isEqualTo(88);
        assertThat(trace.scoreAfter()).as("score 88 → 100").isEqualTo(100);
        assertThat(trace.accepted()).as("MOVE_TO_OPEN 必须被接受").isTrue();
        assertThat(trace.reason())
                .as("reason 是引擎的人类可读描述，不应为空")
                .isNotBlank();

        // ---------- 新 run 快照：请求时刻应已移到 15:00 开放段 ----------
        String repairedStartTime = firstItemStartTime(repaired.inputSnapshot());
        assertThat(repairedStartTime)
                .as("修正后请求时刻应落在 15:00 开放段（B-4.6 §4「移至 15:00 开放段」）")
                .isNotNull();
        assertThat(java.time.LocalTime.parse(repairedStartTime))
                .as("修正后时刻不得再落在 12:30 的午休断档")
                .isAfterOrEqualTo(java.time.LocalTime.of(15, 0));

        // ---------- stateHash 只入库不进契约 ----------
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT state_hash FROM repair_trace WHERE run_id = ?", repairedRunId);
        assertThat(rows).hasSize(1);
        assertThat(String.valueOf(rows.get(0).get("state_hash")))
                .as("stateHash 落库为 64 位小写 hex（A-4.4 口径）")
                .matches("[0-9a-f]{64}");

        // ---------- 旧 run 不被覆盖 ----------
        ReportDto baselineAgain = reportAppService.getReport(tripId, baselineRunId);
        assertThat(baselineAgain.score()).as("源 run 分数不变").isEqualTo(88);
        assertThat(baselineAgain.repairTrace()).as("源 run 轨迹仍为空").isEmpty();
    }

    /**
     * C02/C04 不收敛对照（B-4.6 §1「C02/C04 为护栏对照」）。
     *
     * <p>这里不复刻全部样本（B 已有 {@code B46BaselineRunnerTest} 离线跑），
     * 只验证<b>「引擎给出 NOT_CONVERGED 时，任务照样 DONE、新 run 照常落库」</b>
     * 这条链路语义——护栏拒绝不等于任务失败。
     */
    @Test
    void repairStillProducesNewRunRegardlessOfStatus() throws Exception {
        // 单日 + 周三（石室圣心正常开放，但请求在午休断档）→ MOVE_TO_OPEN 可执行
        Long tripId = createC03Trip();
        Long baselineRunId = runValidationAndGetRunId(tripId);

        JobAcceptedDto accepted = repairJobService.submit(tripId, baselineRunId);
        Long repairedRunId = awaitRepairDone(accepted.jobId());

        ReportDto repaired = reportAppService.getReport(tripId, repairedRunId);
        // 无论收敛与否，新 run 必须落库、旧 run 不变
        assertThat(repaired.runId()).isEqualTo(repairedRunId);
        assertThat(repaired.repairTrace()).as("至少记录一轮尝试").isNotEmpty();
        assertThat(repaired.score()).isBetween(0, 100);
        assertThat(repaired.status()).isIn(RunStatus.CONVERGED, RunStatus.NOT_CONVERGED);

        ReportDto baseline = reportAppService.getReport(tripId, baselineRunId);
        System.out.println("=== DEBUG baselineRunId=" + baselineRunId
                + " score=" + baseline.score()
                + " findings=" + baseline.findings().stream()
                        .map(f -> f.ruleCode() + ":" + f.level() + ":" + f.penalty()).toList());
        assertThat(baseline.repairTrace()).as("源 run 不被写入轨迹").isEmpty();
    }

    // ---------------------------------------------------------------- 工具

    /** C03：单日行程，石室圣心 12:30 请求。 */
    private Long createC03Trip() {
        // 用周三：石室圣心全天（09-11 + 15-17）都有开放段，12:30 必然落在断档
        LocalDate nextWed = LocalDate.now().plusDays(1);
        while (nextWed.getDayOfWeek() != java.time.DayOfWeek.WEDNESDAY) {
            nextWed = nextWed.plusDays(1);
        }
        Long id = tripAppService.create(new com.journey.api.dto.TripCreateReq(
                "广州", nextWed, 1, "STANDARD", 0, 800, List.of("历史建筑"),
                new com.journey.api.dto.OriginDto("广州南站", 113.269, 22.988), "TRANSIT")).id();

        tripItemAppService.updateItems(id, new com.journey.api.dto.TripItemsUpdateReq(
                List.of(new com.journey.api.dto.TripItemsUpdateReq.DayInput(1, "09:00")),
                List.of(new com.journey.api.dto.TripItemsUpdateReq.ItemInput(
                        1, 1, SHISHI_POI_ID, SHISHI_POI_NAME,
                        113.259, 23.117, LUNCH_GAP_TIME, null, null,
                        Boolean.FALSE, Boolean.FALSE)),
                Boolean.TRUE));
        return id;
    }

    private static int countFails(ReportDto report) {
        return (int) report.findings().stream()
                .filter(f -> "FAIL".equals(String.valueOf(f.level())))
                .count();
    }

    @SuppressWarnings("unchecked")
    private static String firstItemStartTime(Map<String, Object> snapshot) {
        Object days = snapshot == null ? null : snapshot.get("days");
        if (!(days instanceof List<?> dayList)) {
            return null;
        }
        for (Object day : dayList) {
            if (day instanceof Map<?, ?> dayMap && dayMap.get("items") instanceof List<?> items) {
                for (Object item : items) {
                    if (item instanceof Map<?, ?> itemMap) {
                        Object t = itemMap.get("requestedStartTime");
                        return t == null ? null : String.valueOf(t);
                    }
                }
            }
        }
        return null;
    }

    private Long runValidationAndGetRunId(Long tripId) {
        JobAcceptedDto accepted = validationJobService.submit(tripId, Boolean.TRUE);
        long deadline = System.currentTimeMillis() + 60_000;
        while (System.currentTimeMillis() < deadline) {
            var s = validationJobService.getJob(accepted.jobId());
            if (s.runId() != null) {
                return s.runId();
            }
            if (s.status() == JobStatus.FAILED) {
                throw new IllegalStateException("校验失败: " + s.errorCode());
            }
            sleep();
        }
        throw new IllegalStateException("校验超时");
    }

    private Long awaitRepairDone(Long jobId) {
        long deadline = System.currentTimeMillis() + 60_000;
        while (System.currentTimeMillis() < deadline) {
            var s = validationJobService.getJob(jobId);
            if (s.status() == JobStatus.DONE) {
                return s.runId();
            }
            if (s.status() == JobStatus.FAILED) {
                throw new IllegalStateException("修正失败: " + s.errorCode());
            }
            sleep();
        }
        throw new IllegalStateException("修正超时");
    }

    private static void sleep() {
        try {
            Thread.sleep(100);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }
}