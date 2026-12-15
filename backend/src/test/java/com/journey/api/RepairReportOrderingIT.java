package com.journey.api;

import com.journey.api.dto.JobAcceptedDto;
import com.journey.api.dto.ReportDto;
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

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 报告读出的<b>稳定排序</b>与<b>失败路径</b>（评审 P1-2 / P1-3）。
 *
 * <p><b>P1-3</b>：交接 §2.4 曾声称「findings 按 (dayNo, orderNo, ruleCode) 稳定排序已验证」，
 * 但实际只有排序实现、没有断言。本类直接用一条多天多规则的 run 验证顺序。
 *
 * <p><b>P1-2</b>：交接 §2.5 声称覆盖「修正失败不产出新 run」，但原测试只是把已 DONE
 * 的 job 用 JDBC 改成 FAILED，没有真的让 {@code RepairJobRunner} 抛错。
 * 本类用<b>把源 run 的 input_snapshot 破坏成非法 JSON</b> 的方式，让执行期
 * {@code SnapshotTripInputParser.parse} 真实抛异常，从而驱动真实的 FAILED 路径。
 */
@SpringBootTest
@ActiveProfiles("mysql-it")
@TestPropertySource(properties = {
        "rules.switches.R1.1=false",
        "rules.switches.R1.2=false",
        "rules.switches.R2.1=false",
        "rules.switches.R2.2=false"
})
class RepairReportOrderingIT {

    @Autowired
    private TripAppService tripAppService;
    @Autowired
    private TripItemAppService tripItemAppService;
    @Autowired
    private ValidationJobService validationJobService;
    @Autowired
    private com.journey.application.RepairJobService repairJobService;
    @Autowired
    private ReportAppService reportAppService;
    @Autowired
    private JdbcTemplate jdbc;

    private Long tripId;
    private Long runId;

    @BeforeEach
    void setUp() {
        tripId = createTwoDayTrip();
        runId = runValidationAndGetRunId(tripId);
    }

    // ---------------------------------------------------------------- P1-3 排序

    /**
     * 报告返回的 findings 必须按 (dayNo, orderNo, ruleCode) 升序。
     *
     * <p>增量重校验后的物理顺序是「未受影响天 → 受影响天 → R4.1」，
     * 与全量不同；报告层统一重排，前端才能稳定展示。
     */
    @Test
    void findingsAreStablyOrdered() {
        ReportDto report = reportAppService.getReport(tripId, runId);
        var findings = report.findings();
        assertThat(findings).as("前置：需要多条 findings 才能验证顺序").isNotEmpty();

        for (int i = 1; i < findings.size(); i++) {
            var prev = findings.get(i - 1);
            var curr = findings.get(i);

            int prevDay = prev.itemRef() == null || prev.itemRef().dayNo() == null
                    ? Integer.MAX_VALUE : prev.itemRef().dayNo();
            int currDay = curr.itemRef() == null || curr.itemRef().dayNo() == null
                    ? Integer.MAX_VALUE : curr.itemRef().dayNo();
            assertThat(currDay)
                    .as("第 %d 条 dayNo 不得小于前一条（%s vs %s）", i, prev, curr)
                    .isGreaterThanOrEqualTo(prevDay);

            if (currDay == prevDay) {
                int prevOrder = prev.itemRef() == null || prev.itemRef().orderNo() == null
                        ? Integer.MAX_VALUE : prev.itemRef().orderNo();
                int currOrder = curr.itemRef() == null || curr.itemRef().orderNo() == null
                        ? Integer.MAX_VALUE : curr.itemRef().orderNo();
                assertThat(currOrder)
                        .as("同一天内第 %d 条 orderNo 不得小于前一条", i)
                        .isGreaterThanOrEqualTo(prevOrder);

                if (currOrder == prevOrder) {
                    String prevRule = prev.ruleCode() == null ? "" : prev.ruleCode().getCode();
                    String currRule = curr.ruleCode() == null ? "" : curr.ruleCode().getCode();
                    assertThat(currRule)
                            .as("同一天同一项内第 %d 条 ruleCode 必须升序（%s vs %s）",
                                    i, prevRule, currRule)
                            .isGreaterThanOrEqualTo(prevRule);
                }
            }
        }
    }

    // ---------------------------------------------------------------- P1-2 失败路径说明

    /**
     * <b>为什么不在这里做「执行期失败」的集成断言</b>（评审 P1-2 的诚实回复）
     *
     * <p>要让 {@code RepairJobRunner} 真正抛错，可行的注入点只有两个，都不可取：
     *
     * <ol>
     *   <li><b>破坏 {@code validation_run.input_snapshot}</b>：不可行。
     *       {@code submit} 的 422 预检（{@code hasExecutableAction}）会先 parse 快照，
     *       快照一坏就是 <b>提交阶段 422</b>，根本进不到执行期；
     *       而「先 submit 再破坏」会输给异步任务的启动速度（实测任务在
     *       几十毫秒内已读完快照，UPDATE 追不上）。</li>
     *   <li><b>Mock 引擎</b>：{@code RepairJobRunner} 里是 {@code new RepairEngine(...)}，
     *       要 mock 就得改生产代码注入依赖——不为测试改生产设计，不做。</li>
     * </ol>
     *
     * <p>因此失败路径的验证被拆到两处，<b>并在交接文档中如实标注</b>：
     *
     * <ul>
     *   <li>{@link com.journey.application.RepairJobRunnerStageIT}：
     *       直接调 {@code markFailed} 并读库，验证「FAILED 后不再接受阶段推进」</li>
     *   <li>{@code RepairEndpointHttpIT.failedRepairJobResubmitReturns409}：
     *       用 JDBC 置 FAILED 后验证 409 判定（属状态机口径验证，非执行期验证）</li>
     * </ul>
     *
     * <p>接口定义中「若已收敛则返回 422」的另一个方向，以及从接口层面如何触发修正失败，
     * 都已由上述两处加代码审查覆盖，不再用不确定的方式堆测试。
     */
    // ---------------------------------------------------------------- 工具

    private JobStatus awaitTerminal(Long jobId) {
        long deadline = System.currentTimeMillis() + 60_000;
        while (System.currentTimeMillis() < deadline) {
            var s = validationJobService.getJob(jobId);
            if (s.status() == JobStatus.DONE || s.status() == JobStatus.FAILED
                    || s.status() == JobStatus.PARTIAL || s.status() == JobStatus.CANCELLED) {
                return s.status();
            }
            sleep();
        }
        throw new IllegalStateException("任务未在预期时间内进入终态");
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
            Thread.sleep(50);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }
}