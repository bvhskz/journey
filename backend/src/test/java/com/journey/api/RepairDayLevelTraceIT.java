package com.journey.api;

import com.journey.api.dto.JobAcceptedDto;
import com.journey.api.dto.ReportDto;
import com.journey.api.dto.RepairTraceDto;
import com.journey.application.ReportAppService;
import com.journey.application.TripAppService;
import com.journey.application.TripItemAppService;
import com.journey.application.ValidationJobService;
import com.journey.domain.enums.JobStatus;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 轨迹的<b>日级动作</b>与<b>无目标动作</b>投影（4.8 任务书 §2「trace 完整性」）。
 *
 * <p><b>REOPTIMIZE_ROUTE 是日级动作</b>：契约要求 {@code targetItem={dayNo, 0}}。
 * 这不是「第 0 个项」，而是「这一整天」的约定写法。
 *
 * <p><b>自包含（评审 P0-1）</b>：本类<b>不依赖其他测试遗留的数据</b>。
 * 每个用例在 {@link #setUp()} 里自己建行程、跑一次真实校验拿到 runId，
 * 用完在 {@link #tearDown()} 清理自己插入的轨迹行。
 * 这样可以单独 {@code mvn verify -Dit.test=RepairDayLevelTraceIT} 在任何全新库上跑通。
 *
 * <p><b>为什么用库内注入而不是构造完整引擎场景</b>：REOPTIMIZE_ROUTE 的前置条件是
 * R3.1 WARN + 2-opt 可优化，构造稳定场景成本高、且依赖通勤 fixture 细节。
 * 而本用例要验证的是<b>「落库 → 读取 → 投影」这条链路对日级 target 的处理</b>，
 * 这部分与引擎如何产生该动作无关——直接往 repair_trace 写一条日级记录，
 * 调 ReportAppService 读出来比对，覆盖更精准（也不会因引擎策略变化而失效）。
 */
@SpringBootTest
@ActiveProfiles("mysql-it")
@TestPropertySource(properties = {
        "rules.switches.R1.1=false",
        "rules.switches.R1.2=false",
        "rules.switches.R2.1=false",
        "rules.switches.R2.2=false"
})
class RepairDayLevelTraceIT {

    /** 注入用的迭代号。避开源码里的真实迭代（从 1 开始，通常 1-3 轮）。 */
    private static final int DAY_LEVEL_ITERATION = 99;
    private static final int NO_TARGET_ITERATION = 98;

    @Autowired
    private TripAppService tripAppService;
    @Autowired
    private TripItemAppService tripItemAppService;
    @Autowired
    private ValidationJobService validationJobService;
    @Autowired
    private ReportAppService reportAppService;
    @Autowired
    private JdbcTemplate jdbc;

    private Long tripId;
    private Long runId;
    private int baselineTraceCount;

    @BeforeEach
    void setUp() {
        // 完全自包含：自建行程 → 自跑校验 → 自取 runId
        tripId = createTwoDayTrip();
        runId = runValidationAndGetRunId(tripId);
        baselineTraceCount = reportAppService.getReport(tripId, runId).repairTrace().size();
    }

    @AfterEach
    void tearDown() {
        // 清掉本类注入的轨迹，保证不残留、不影响其他用例
        jdbc.update("DELETE FROM repair_trace WHERE run_id = ? AND iteration IN (?, ?)",
                runId, DAY_LEVEL_ITERATION, NO_TARGET_ITERATION);
    }

    /**
     * 日级动作 {@code REOPTIMIZE_ROUTE}：{@code targetItem={dayNo,0}}。
     */
    @Test
    void dayLevelActionProjectsDayNoZeroOrderNo() {
        insertTrace(DAY_LEVEL_ITERATION, "REOPTIMIZE_ROUTE", null, 2, 0, 88, 88, false,
                "2-opt 未严格改善，回滚", "0123456789abcdef0123456789abcdef"
                        + "0123456789abcdef0123456789abcdef");

        ReportDto report = reportAppService.getReport(tripId, runId);
        RepairTraceDto trace = findTrace(report, DAY_LEVEL_ITERATION);

        assertThat(trace.actionCode().name()).isEqualTo("REOPTIMIZE_ROUTE");
        assertThat(trace.targetItem())
                .as("日级动作的 targetItem 不能为 null（契约写成 {dayNo,0}）")
                .isNotNull();
        assertThat(trace.targetItem().dayNo())
                .as("REOPTIMIZE_ROUTE 的 targetItem.dayNo 是目标天")
                .isEqualTo(2);
        assertThat(trace.targetItem().orderNo())
                .as("REOPTIMIZE_ROUTE 是日级动作，orderNo 约定为 0")
                .isZero();
        assertThat(trace.accepted()).as("回滚轮 accepted=false").isFalse();
        assertThat(trace.reason())
                .as("reason 原样保留引擎的描述，不被 actionCode 覆盖")
                .isEqualTo("2-opt 未严格改善，回滚");

        // 清理后应恢复原有条数
        jdbc.update("DELETE FROM repair_trace WHERE run_id = ? AND iteration = ?",
                runId, DAY_LEVEL_ITERATION);
        assertThat(reportAppService.getReport(tripId, runId).repairTrace())
                .as("清理后应恢复原有条数")
                .hasSize(baselineTraceCount);
    }

    /**
     * 两列都为空 → {@code targetItem=null}。
     *
     * <p>与日级动作区分：只有 {@code target_day_no} 与 {@code target_order_no}
     * <b>都</b>为 NULL 才投影为 null。
     */
    @Test
    void bothTargetColumnsNullProjectsNullTarget() {
        insertTrace(NO_TARGET_ITERATION, "DELETE_ITEM", null, null, null, 88, 100, true,
                "删除后收敛", "fedcba9876543210fedcba9876543210"
                        + "fedcba9876543210fedcba9876543210");

        ReportDto report = reportAppService.getReport(tripId, runId);
        RepairTraceDto trace = findTrace(report, NO_TARGET_ITERATION);

        assertThat(trace.targetItem()).as("两列都为空 → targetItem=null").isNull();
        assertThat(trace.scoreBefore()).isEqualTo(88);
        assertThat(trace.scoreAfter()).isEqualTo(100);
        assertThat(trace.accepted()).isTrue();
        assertThat(trace.reason()).isEqualTo("删除后收敛");
    }

    // ---------------------------------------------------------------- 工具

    private void insertTrace(int iteration, String actionCode, Long targetItemId,
                             Integer dayNo, Integer orderNo,
                             int scoreBefore, int scoreAfter, boolean accepted,
                             String reason, String stateHash) {
        jdbc.update("INSERT INTO repair_trace "
                        + "(run_id, iteration, action_code, target_item_id, target_day_no, "
                        + "target_order_no, state_hash, fail_count_before, fail_count_after, "
                        + "weighted_penalty_before, weighted_penalty_after, "
                        + "score_before, score_after, accepted, reason, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NOW())",
                runId, iteration, actionCode, targetItemId, dayNo, orderNo, stateHash,
                accepted ? 1 : 1, accepted ? 0 : 1,
                12, accepted ? 0 : 12,
                scoreBefore, scoreAfter, accepted ? 1 : 0, reason);
    }

    private static RepairTraceDto findTrace(ReportDto report, int iteration) {
        return report.repairTrace().stream()
                .filter(t -> t.iteration() == iteration)
                .findFirst()
                .orElseThrow(() -> new AssertionError("未找到 iteration=" + iteration + " 的轨迹"));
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

    private static void sleep() {
        try {
            Thread.sleep(100);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }
}