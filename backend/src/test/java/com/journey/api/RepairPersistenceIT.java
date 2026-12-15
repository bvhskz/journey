package com.journey.api;

import com.journey.api.dto.JobAcceptedDto;
import com.journey.api.dto.ReportDto;
import com.journey.application.RepairJobService;
import com.journey.application.ReportAppService;
import com.journey.application.TripAppService;
import com.journey.application.TripItemAppService;
import com.journey.application.ValidationJobService;
import com.journey.domain.enums.JobStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 修正落库与报告读取的强断言（评审 P1-3）。
 *
 * <p>补齐集成测试缺失的部分：
 * <ul>
 *   <li><b>新 run 快照</b>：与源 run 逐字段比对——<b>只应变化被动作改动的字段</b>，
 *       {@code itemId}、{@code categoryRuleId} 等必须保留</li>
 *   <li><b>旧 run 完全不变</b>：{@code reportSnapshot} / {@code score} / {@code status}
 *       / findings 数量在修正前后一致</li>
 *   <li><b>repairTrace 与库内一一对应</b>：条数、字段、顺序</li>
 *   <li><b>targetItem 还原</b>：来自落库坐标，不是 join 当前 trip_item</li>
 *   <li><b>accepted=false 可见</b>：拒绝轮也落库并返回</li>
 *   <li><b>GET report?runId=</b>：旧 run 可读，缺省最新</li>
 * </ul>
 */
@SpringBootTest
@ActiveProfiles("mysql-it")
@TestPropertySource(properties = {
        "rules.switches.R1.1=false",
        "rules.switches.R1.2=false",
        "rules.switches.R2.1=false",
        "rules.switches.R2.2=false"
})
class RepairPersistenceIT {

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

    private Long tripId;
    private Long runId;

    @BeforeEach
    void setUp() {
        tripId = createTwoDayTrip();
        runId = runValidationAndGetRunId();
    }

    // ---------------------------------------------------------------- 新 run 快照

    @Test
    void newRunSnapshotKeepsItemIdAndCategoryRuleId() throws Exception {
        ReportDto source = reportAppService.getReport(tripId, runId);

        JobAcceptedDto accepted = repairJobService.submit(tripId, runId);
        Long newRunId = awaitRepairDone(accepted.jobId());
        ReportDto repaired = reportAppService.getReport(tripId, newRunId);

        List<Map<String, Object>> sourceItems = itemsOf(source.inputSnapshot());
        List<Map<String, Object>> repairedItems = itemsOf(repaired.inputSnapshot());

        // 项集合不变（动作只交换时段/改字段，不增删）
        assertThat(repairedItems).hasSameSizeAs(sourceItems);

        // 逐个 itemId 比对：itemId 与 categoryRuleId 必须原样保留
        for (Map<String, Object> repairedItem : repairedItems) {
            Object itemId = repairedItem.get("itemId");
            Map<String, Object> sourceItem = sourceItems.stream()
                    .filter(it -> String.valueOf(it.get("itemId")).equals(String.valueOf(itemId)))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("新快照出现了源快照没有的 itemId: " + itemId));

            assertThat(repairedItem.get("categoryRuleId"))
                    .as("itemId=%s 的 categoryRuleId 必须保留（评审 P0-4）", itemId)
                    .isEqualTo(sourceItem.get("categoryRuleId"));
            assertThat(repairedItem.get("amapPoiId"))
                    .as("itemId=%s 的 amapPoiId", itemId)
                    .isEqualTo(sourceItem.get("amapPoiId"));
        }
    }

    // ---------------------------------------------------------------- 旧 run 不变

    @Test
    void sourceRunIsCompletelyUnchanged() throws Exception {
        ReportDto before = reportAppService.getReport(tripId, runId);
        Integer findingCountBefore = jdbc.queryForObject(
                "SELECT COUNT(*) FROM validation_finding WHERE run_id = ?", Integer.class, runId);

        JobAcceptedDto accepted = repairJobService.submit(tripId, runId);
        awaitRepairDone(accepted.jobId());

        ReportDto after = reportAppService.getReport(tripId, runId);

        assertThat(after.runId()).isEqualTo(runId);
        assertThat(after.score()).as("源 run 的 score 不变").isEqualTo(before.score());
        assertThat(after.status()).as("源 run 的 status 不变").isEqualTo(before.status());
        assertThat(after.reportSnapshot()).as("源 run 的报告快照不变")
                .isEqualTo(before.reportSnapshot());
        assertThat(after.inputSnapshot()).as("源 run 的输入快照不变")
                .isEqualTo(before.inputSnapshot());
        assertThat(after.findings()).as("源 run 的 findings 不变")
                .hasSize(before.findings().size());
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM validation_finding WHERE run_id = ?", Integer.class, runId))
                .as("源 run 的 findings 行数不变")
                .isEqualTo(findingCountBefore);
        assertThat(after.repairTrace()).as("源 run 未修正，轨迹为空").isEmpty();
    }

    // ---------------------------------------------------------------- 轨迹一致性

    @Test
    void repairTraceMatchesDatabaseRowByRow() throws Exception {
        JobAcceptedDto accepted = repairJobService.submit(tripId, runId);
        Long newRunId = awaitRepairDone(accepted.jobId());

        ReportDto report = reportAppService.getReport(tripId, newRunId);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT iteration, action_code, fail_count_before, fail_count_after, "
                        + "weighted_penalty_before, weighted_penalty_after, "
                        + "score_before, score_after, accepted, reason, "
                        + "target_day_no, target_order_no "
                        + "FROM repair_trace WHERE run_id = ? ORDER BY iteration ASC, id ASC",
                newRunId);

        assertThat(report.repairTrace()).as("报告轨迹条数与库内一致")
                .hasSize(rows.size());

        for (int i = 0; i < rows.size(); i++) {
            Map<String, Object> row = rows.get(i);
            var trace = report.repairTrace().get(i);

            assertThat(trace.iteration()).isEqualTo(((Number) row.get("iteration")).intValue());
            assertThat(trace.actionCode().name()).isEqualTo(row.get("action_code"));
            assertThat(trace.failCountBefore())
                    .isEqualTo(((Number) row.get("fail_count_before")).intValue());
            assertThat(trace.failCountAfter())
                    .isEqualTo(((Number) row.get("fail_count_after")).intValue());
            assertThat(trace.scoreBefore())
                    .isEqualTo(((Number) row.get("score_before")).intValue());
            assertThat(trace.scoreAfter())
                    .isEqualTo(((Number) row.get("score_after")).intValue());
            // P1-B：加权惩罚（未封顶）也必须逐行对齐——它是字典序比较的依据，
            // 报告页要展示「未封顶惩罚和」，与库内不一致会误导用户
            assertThat(trace.weightedPenaltyBefore())
                    .as("第 %d 轮 weightedPenaltyBefore", i + 1)
                    .isEqualByComparingTo(new BigDecimal(
                            String.valueOf(row.get("weighted_penalty_before"))));
            assertThat(trace.weightedPenaltyAfter())
                    .as("第 %d 轮 weightedPenaltyAfter", i + 1)
                    .isEqualByComparingTo(new BigDecimal(
                            String.valueOf(row.get("weighted_penalty_after"))));
            // MySQL 的 TINYINT(1) 被 JDBC 映射成 Boolean，按类型分支处理
            Object acceptedRaw = row.get("accepted");
            boolean acceptedExpected = acceptedRaw instanceof Boolean b ? b
                    : ((Number) acceptedRaw).intValue() == 1;
            assertThat(trace.accepted()).isEqualTo(acceptedExpected);
            // reason 必须原样落库（评审补充：不能用 actionCode 覆盖）
            assertThat(trace.reason())
                    .as("第 %d 轮 reason 应与库内一致", i + 1)
                    .isEqualTo(row.get("reason"));

            // targetItem 由落库坐标还原（不 join 当前 trip_item）
            Number targetDayNo = (Number) row.get("target_day_no");
            Number targetOrderNo = (Number) row.get("target_order_no");
            if (targetDayNo == null && targetOrderNo == null) {
                assertThat(trace.targetItem()).isNull();
            } else {
                assertThat(trace.targetItem()).as("第 %d 轮 targetItem 应还原", i + 1).isNotNull();
                assertThat(trace.targetItem().dayNo())
                        .isEqualTo(targetDayNo == null ? 0 : targetDayNo.intValue());
                assertThat(trace.targetItem().orderNo())
                        .isEqualTo(targetOrderNo == null ? 0 : targetOrderNo.intValue());
            }
        }
    }

    /** 修正成功时，最后一轮必须 accepted=true 且 fail 数下降。 */
    @Test
    void acceptedTraceShowsImprovement() throws Exception {
        JobAcceptedDto accepted = repairJobService.submit(tripId, runId);
        Long newRunId = awaitRepairDone(accepted.jobId());

        ReportDto report = reportAppService.getReport(tripId, newRunId);
        List<Boolean> acceptedFlags = report.repairTrace().stream()
                .map(t -> t.accepted()).toList();

        assertThat(acceptedFlags)
                .as("成功修正的轨迹里至少有一轮被接受")
                .contains(Boolean.TRUE);

        ReportDto source = reportAppService.getReport(tripId, runId);
        int sourceFails = countFails(source);
        int repairedFails = countFails(report);

        assertThat(repairedFails)
                .as("修正后 fail 数应少于源 run（%d → %d）", sourceFails, repairedFails)
                .isLessThan(sourceFails);
        assertThat(report.score()).as("修正后评分应不低于源 run")
                .isGreaterThanOrEqualTo(source.score());
        assertThat(report.iterations()).as("迭代轮数应 > 0").isGreaterThan(0);
    }

    // ---------------------------------------------------------------- 报告读取

    @Test
    void getReportByRunIdReadsOldRun() throws Exception {
        JobAcceptedDto accepted = repairJobService.submit(tripId, runId);
        Long newRunId = awaitRepairDone(accepted.jobId());

        // 缺省 → 最新 run
        assertThat(reportAppService.getReport(tripId, null).runId()).isEqualTo(newRunId);
        // 指定旧 run → 旧 run
        assertThat(reportAppService.getReport(tripId, runId).runId()).isEqualTo(runId);
        // 指定新 run → 新 run
        assertThat(reportAppService.getReport(tripId, newRunId).runId()).isEqualTo(newRunId);
    }

    /** 未修正的运行（普通校验 run）必须返回空轨迹数组，不是 null。 */
    @Test
    void validationRunReturnsEmptyTrace() {
        ReportDto report = reportAppService.getReport(tripId, runId);
        assertThat(report.repairTrace()).isNotNull().isEmpty();
        // 普通校验 run 在 4.3 后也有 score / status（评审 P1-5）
        assertThat(report.score()).isNotNull();
        assertThat(report.status()).isNotNull();
        assertThat(report.iterations()).isZero();
    }


    // ---------------------------------------------------------------- P1-B 补充

    /**
     * {@code accepted=false} 的轨迹轮次必须能通过 API 读到。
     *
     * <p>引擎的降级建议 / 回滚轮都记 {@code accepted=false}，这是审计信息：
     * 报告页要能说明「引擎试过这个动作但没带来改进，已回滚」。
     * 若 API 把它过滤掉，前端就只能看到「什么都没做」。
     */
    @Test
    void rejectedTraceRoundsAreVisible() throws Exception {
        // 真实降级场景：周二闭馆的固定预约项（MOVE_TO_OPEN 降级建议）+ 同日跨度超限（DELETE_ITEM 可执行）。
        // 实测轨迹包含 accepted=false（固定预约不可移动）与 accepted=true（删除非必去项）。
        Long rejectedTripId = createRejectedTraceTrip();
        Long rejectedRunId = runValidationAndGetRunId(rejectedTripId);

        JobAcceptedDto accepted = repairJobService.submit(rejectedTripId, rejectedRunId);
        Long newRunId = awaitRepairDone(accepted.jobId());

        ReportDto report = reportAppService.getReport(rejectedTripId, newRunId);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT iteration, action_code, accepted, reason "
                        + "FROM repair_trace WHERE run_id = ? ORDER BY iteration ASC, id ASC",
                newRunId);

        // 库里 accepted=false 的行数
        long rejectedInDb = rows.stream()
                .filter(r -> {
                    Object raw = r.get("accepted");
                    return raw instanceof Boolean b ? !b : ((Number) raw).intValue() == 0;
                })
                .count();
        // API 里 accepted=false 的条数
        long rejectedInApi = report.repairTrace().stream()
                .filter(t -> !t.accepted())
                .count();

        assertThat(rejectedInDb)
                .as("真实降级场景必须产生 accepted=false 轨迹")
                .isGreaterThan(0);
        assertThat(rejectedInApi)
                .as("accepted=false 的轮次必须原样出现在 API 结果里（库内 %d 条）", rejectedInDb)
                .isEqualTo(rejectedInDb);
        report.repairTrace().stream()
                .filter(t -> !t.accepted())
                .findFirst()
                .ifPresent(t -> {
                    assertThat(t.actionCode()).as("降级轮也必须带动作码").isNotNull();
                    assertThat(t.reason()).as("降级轮必须带原因").isNotBlank();
                });
    }

    /**
     * 构造稳定产生 accepted=false 的真实场景：
     * 周二闭馆的陈家祠固定预约（MOVE_TO_OPEN 降级为建议）+ 广州塔 19:00 导致同日跨度超限
     * （DELETE_ITEM 可执行，删除非必去项）。
     */
    private Long createRejectedTraceTrip() {
        LocalDate nextTuesday = LocalDate.now().plusDays(1);
        while (nextTuesday.getDayOfWeek() != java.time.DayOfWeek.TUESDAY) {
            nextTuesday = nextTuesday.plusDays(1);
        }
        Long id = tripAppService.create(new com.journey.api.dto.TripCreateReq(
                "广州", nextTuesday, 1, "STANDARD", 0, 800, List.of(),
                new com.journey.api.dto.OriginDto("广州南站", 113.269, 22.988), "TRANSIT")).id();
        tripItemAppService.updateItems(id, new com.journey.api.dto.TripItemsUpdateReq(
                List.of(new com.journey.api.dto.TripItemsUpdateReq.DayInput(1, "09:00")),
                List.of(
                        new com.journey.api.dto.TripItemsUpdateReq.ItemInput(
                                1, 1, "B00140B59N", "陈家祠",
                                113.245448, 23.12715, "10:30", null, null,
                                Boolean.TRUE, Boolean.FALSE),
                        new com.journey.api.dto.TripItemsUpdateReq.ItemInput(
                                1, 2, "B0IUPDSJHU", "永庆坊",
                                113.237495, 23.114821, null, null, null,
                                Boolean.FALSE, Boolean.FALSE),
                        new com.journey.api.dto.TripItemsUpdateReq.ItemInput(
                                1, 3, "B0FFHOSSGH", "沙面",
                                113.244611, 23.108002, "10:00", null, null,
                                Boolean.FALSE, Boolean.FALSE),
                        new com.journey.api.dto.TripItemsUpdateReq.ItemInput(
                                1, 4, "B00140WBI1", "广州塔",
                                113.324521, 23.106428, "19:00", null, null,
                                Boolean.FALSE, Boolean.FALSE)),
                Boolean.TRUE));
        return id;
    }

    // ---------------------------------------------------------------- 工具

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> itemsOf(Map<String, Object> snapshot) {
        Object days = snapshot == null ? null : snapshot.get("days");
        if (!(days instanceof List<?> dayList)) {
            return List.of();
        }
        List<Map<String, Object>> items = new java.util.ArrayList<>();
        for (Object day : dayList) {
            if (day instanceof Map<?, ?> map && map.get("items") instanceof List<?> list) {
                for (Object item : list) {
                    items.add((Map<String, Object>) item);
                }
            }
        }
        return items;
    }

    private static int countFails(ReportDto report) {
        return (int) report.findings().stream()
                .filter(f -> "FAIL".equals(String.valueOf(f.level())))
                .count();
    }

    private Long createTwoDayTrip() {
        LocalDate nextTuesday = LocalDate.now().plusDays(1);
        while (nextTuesday.getDayOfWeek() != java.time.DayOfWeek.TUESDAY) {
            nextTuesday = nextTuesday.plusDays(1);
        }
        Long id = tripAppService.create(new com.journey.api.dto.TripCreateReq(
                "广州", nextTuesday, 2, "STANDARD", 0, 800, List.of(),
                new com.journey.api.dto.OriginDto("广州南站", 113.269, 22.988), "TRANSIT")).id();
        tripItemAppService.updateItems(id, new com.journey.api.dto.TripItemsUpdateReq(
                List.of(new com.journey.api.dto.TripItemsUpdateReq.DayInput(1, "09:00"),
                        new com.journey.api.dto.TripItemsUpdateReq.DayInput(2, "09:00")),
                List.of(
                        new com.journey.api.dto.TripItemsUpdateReq.ItemInput(
                                1, 1, "B00140B59N", "陈家祠",
                                113.245448, 23.12715, "10:00", null, null,
                                Boolean.FALSE, Boolean.FALSE),
                        new com.journey.api.dto.TripItemsUpdateReq.ItemInput(
                                2, 1, "B0FFHOSSGH", "沙面",
                                113.243, 23.108, "10:00", null, null,
                                Boolean.FALSE, Boolean.FALSE)),
                Boolean.TRUE));
        return id;
    }

    private Long runValidationAndGetRunId() {
        return runValidationAndGetRunId(tripId);
    }

    private Long runValidationAndGetRunId(Long id) {
        JobAcceptedDto accepted = validationJobService.submit(id, Boolean.TRUE);
        long deadline = System.currentTimeMillis() + 60_000;
        while (System.currentTimeMillis() < deadline) {
            var status = validationJobService.getJob(accepted.jobId());
            if (status.runId() != null) {
                return status.runId();
            }
            if (status.status() == JobStatus.FAILED) {
                throw new IllegalStateException("校验失败: " + status.errorCode());
            }
            sleep();
        }
        throw new IllegalStateException("校验超时");
    }

    private Long awaitRepairDone(Long jobId) {
        long deadline = System.currentTimeMillis() + 60_000;
        while (System.currentTimeMillis() < deadline) {
            var status = validationJobService.getJob(jobId);
            if (status.status() == JobStatus.DONE) {
                return status.runId();
            }
            if (status.status() == JobStatus.FAILED) {
                throw new IllegalStateException("修正失败: " + status.errorCode());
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