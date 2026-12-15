package com.journey.api;

import com.journey.api.dto.JobAcceptedDto;
import com.journey.api.dto.ReportDto;
import com.journey.api.dto.TripCreateReq;
import com.journey.api.dto.TripItemsUpdateReq;
import com.journey.api.error.BizException;
import com.journey.api.error.ErrorCode;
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

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 修正任务契约测试矩阵（阶段四 4.3 验收项）。
 *
 * <p>覆盖任务书列出的<b>全部判定顺序与错误码</b>：
 * <ol>
 *   <li>404 先于 409（runId 非法但已有运行中任务时仍返回 40401）</li>
 *   <li>10 秒幂等先于 409（同一 run 窗口内重复提交返回同一 jobId，含任务运行中）</li>
 *   <li>窗口外同一 run → 40901</li>
 *   <li>已有 QUEUED/RUNNING → 40901</li>
 *   <li>运行已收敛 / 无 fail → 42201</li>
 * </ol>
 *
 * <p>走真实 Spring 容器 + MySQL + A 的 4.4/4.5 引擎。
 */
@SpringBootTest
@ActiveProfiles("mysql-it")
@TestPropertySource(properties = {
        // 关掉联网规则：契约矩阵只验判定链，不需要真实高德
        "rules.switches.R1.1=false",
        "rules.switches.R1.2=false",
        "rules.switches.R2.1=false",
        "rules.switches.R2.2=false"
})
class RepairContractIT {

    /** 排在 06:00（早于开放时段）→ 必然触发 R2.3 FAIL，修正才有可执行动作。 */
    private static final String FAIL_TRIGGERING_TIME = "06:00";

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
        tripId = createTripAndItems();
        runId = runValidationAndGetRunId();
    }

    // ---------------------------------------------------------------- ② 40401

    @Test
    void tripNotFoundReturns404() {
        assertThatThrownBy(() -> repairJobService.submit(999999L, runId))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.NOT_FOUND);
    }

    @Test
    void runNotFoundReturns404() {
        assertThatThrownBy(() -> repairJobService.submit(tripId, 999999L))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.NOT_FOUND);
    }

    @Test
    void runNotBelongingToTripReturns404() {
        Long otherTrip = createTripAndItems();
        Long otherRun = runValidationAndGetRunId(otherTrip);

        assertThatThrownBy(() -> repairJobService.submit(tripId, otherRun))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.NOT_FOUND);
    }

    /** 关键顺序：runId 非法 + 已有运行中任务 → 仍返回 40401（404 先于 409）。 */
    @Test
    void invalidRunReturns404EvenWhenActiveJobExists() {
        JobAcceptedDto running = validationJobService.submit(tripId, Boolean.TRUE);

        assertThatThrownBy(() -> repairJobService.submit(tripId, 999999L))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.NOT_FOUND);

        awaitJobTerminal(running.jobId());
    }

    // ---------------------------------------------------------------- ③ 10 秒幂等

    @Test
    void repeatedSubmitWithin10sReturnsSameJobId() {
        JobAcceptedDto first = repairJobService.submit(tripId, runId);
        JobAcceptedDto second = repairJobService.submit(tripId, runId);

        assertThat(second.jobId()).isEqualTo(first.jobId());
    }

    // ---------------------------------------------------------------- ④ 40901

    @Test
    void sameRunOutsideWindowReturns409() throws Exception {
        JobAcceptedDto first = repairJobService.submit(tripId, runId);
        awaitJobTerminal(first.jobId());

        // 把任务创建时间回拨 20 秒，模拟「超出 10 秒幂等窗口」
        jdbc.update("UPDATE validation_job SET created_at = DATE_SUB(created_at, INTERVAL ? SECOND) "
                + "WHERE id = ?", 20, first.jobId());

        assertThatThrownBy(() -> repairJobService.submit(tripId, runId))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.CONFLICT);
    }

    @Test
    void activeJobBlocksNewRepair() {
        JobAcceptedDto running = validationJobService.submit(tripId, Boolean.TRUE);

        assertThatThrownBy(() -> repairJobService.submit(tripId, runId))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.CONFLICT);

        awaitJobTerminal(running.jobId());
    }

    // ---------------------------------------------------------------- ⑤ 42201

    /**
     * 无 fail 的运行 → 42201。
     *
     * <p>构造方式：换一个「开放时段覆盖全周」的 POI（沙面 B0FFHOSSGH），
     * 且当天不是该 POI 的闭馆日，从而所有规则 PASS，没有可修正项。
     */
    @Test
    void convergedRunReturns422() {
        // 用沙面（全天候开放的街区地标），避开陈家祠的周二闭馆
        Long cleanTripId = createTripWithPoi("B0FFHOSSGH", "沙面");
        Long cleanRun = runValidationAndGetRunId(cleanTripId);

        assertThatThrownBy(() -> repairJobService.submit(cleanTripId, cleanRun))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.UNPROCESSABLE);
    }

    /** 用指定 POI 建一个行程（用于构造「无 fail」场景）。 */
    private Long createTripWithPoi(String amapPoiId, String poiName) {
        var req = new TripCreateReq("广州", nextWeekday(java.time.DayOfWeek.WEDNESDAY), 1,
                "STANDARD", 0, 800, List.of(),
                new com.journey.api.dto.OriginDto("广州南站", 113.269, 22.988), "TRANSIT");
        Long id = tripAppService.create(req).id();
        tripItemAppService.updateItems(id, new TripItemsUpdateReq(
                List.of(new TripItemsUpdateReq.DayInput(1, "09:00")),
                List.of(new TripItemsUpdateReq.ItemInput(
                        1, 1, amapPoiId, poiName,
                        113.243, 23.108, "10:00", null, null,
                        Boolean.FALSE, Boolean.TRUE)),
                Boolean.TRUE));
        return id;
    }

    // ---------------------------------------------------------------- 成功路径

    @Test
    void firstSubmitAcceptsAndCreatesNewRun() {
        JobAcceptedDto accepted = repairJobService.submit(tripId, runId);
        assertThat(accepted.jobId()).isPositive();

        Long newRunId = awaitJobDone(accepted.jobId());

        var status = validationJobService.getJob(accepted.jobId());
        assertThat(status.status()).isEqualTo(JobStatus.DONE);
        // 修正完成后 runId 指向新建的修正运行
        assertThat(status.runId()).isNotNull().isNotEqualTo(runId);

        // 缺省报告读最新 run，即修正后的 run
        ReportDto latest = reportAppService.getReport(tripId, null);
        assertThat(latest.runId()).isEqualTo(newRunId);

        // 源 run 仍可读，且未修正 → 轨迹为空
        ReportDto source = reportAppService.getReport(tripId, runId);
        assertThat(source.runId()).isEqualTo(runId);
        assertThat(source.repairTrace()).as("源 run 未修正，轨迹为空").isEmpty();
    }

    @Test
    void repairRunHasTraceAndScore() {
        JobAcceptedDto accepted = repairJobService.submit(tripId, runId);
        Long newRunId = awaitJobDone(accepted.jobId());

        ReportDto repaired = reportAppService.getReport(tripId, newRunId);
        // 新 run 的轨迹落库（引擎至少尝试过一次动作）
        assertThat(repaired.repairTrace())
                .as("runId=%d 的轨迹", newRunId)
                .isNotEmpty();
        // 评分与状态由 A 的引擎产出
        assertThat(repaired.score()).isNotNull();
        assertThat(repaired.status()).isNotNull();
        assertThat(repaired.iterations()).isGreaterThanOrEqualTo(0);
        // 轨迹每项都有动作与前后指标
        repaired.repairTrace().forEach(t -> {
            assertThat(t.actionCode()).isNotNull();
            assertThat(t.failCountBefore()).isNotNull();
            assertThat(t.failCountAfter()).isNotNull();
            assertThat(t.accepted()).isNotNull();
        });
    }

    // ---------------------------------------------------------------- 工具

    private Long createTripAndItems() {
        // 【2 日游 + 周二】构造「有可执行动作」的稳定场景：
        //
        //   第 1 天（周二）：陈家祠 —— 开放时段不含 weekday=2（周二闭馆）→ R2.3 FAIL
        //   第 2 天（周三）：沙面   —— 正常开放
        //
        // 这样 MOVE_TO_OPEN 的「与相邻日交换」前置条件成立（dayNo±1 存在且非 fixed_booking），
        // 引擎有可执行动作，不会在 submit 预检被判 42201。
        //
        // 单日行程不行：闭馆日没有相邻日可换，MOVE_TO_OPEN 降级为建议（不可执行），
        // 预检会正确返回 42201——那本身是 P0-2 要的行为，但不适合当成功路径用例。
        LocalDate nextTuesday = nextWeekday(java.time.DayOfWeek.TUESDAY);
        Long id = tripAppService.create(new TripCreateReq(
                "广州", nextTuesday, 2, "STANDARD", 0, 800, List.of(),
                new com.journey.api.dto.OriginDto("广州南站", 113.269, 22.988), "TRANSIT")).id();

        tripItemAppService.updateItems(id, new TripItemsUpdateReq(
                List.of(new TripItemsUpdateReq.DayInput(1, "09:00"),
                        new TripItemsUpdateReq.DayInput(2, "09:00")),
                List.of(
                        // 第 1 天（周二）：陈家祠闭馆 → R2.3 FAIL
                        new TripItemsUpdateReq.ItemInput(
                                1, 1, "B00140B59N", "陈家祠",
                                113.245448, 23.12715, "10:00", null, null,
                                Boolean.FALSE, Boolean.FALSE),
                        // 第 2 天（周三）：沙面正常开放
                        new TripItemsUpdateReq.ItemInput(
                                2, 1, "B0FFHOSSGH", "沙面",
                                113.243, 23.108, "10:00", null, null,
                                Boolean.FALSE, Boolean.FALSE)),
                Boolean.TRUE));
        return id;
    }

    /** 取「今天之后最近的某星期几」（今天就是则取下周）。 */
    private static LocalDate nextWeekday(java.time.DayOfWeek target) {
        LocalDate date = LocalDate.now().plusDays(1);
        while (date.getDayOfWeek() != target) {
            date = date.plusDays(1);
        }
        return date;
    }

    private TripItemsUpdateReq itemsReq(String requestedStartTime) {
        return new TripItemsUpdateReq(
                List.of(new TripItemsUpdateReq.DayInput(1, "09:00")),
                List.of(new TripItemsUpdateReq.ItemInput(
                        1, 1, "B00140B59N", "陈家祠",
                        113.245448, 23.12715, requestedStartTime, null, null,
                        Boolean.FALSE, Boolean.TRUE)),
                Boolean.TRUE);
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
                throw new IllegalStateException("校验任务失败: " + status.errorCode());
            }
            sleep(100);
        }
        throw new IllegalStateException("校验任务超时");
    }

    private Long awaitJobDone(Long jobId) {
        long deadline = System.currentTimeMillis() + 60_000;
        while (System.currentTimeMillis() < deadline) {
            var status = validationJobService.getJob(jobId);
            if (status.status() == JobStatus.DONE) {
                assertThat(status.runId()).as("DONE 时必须有新 runId").isNotNull();
                return status.runId();
            }
            if (status.status() == JobStatus.FAILED) {
                throw new IllegalStateException("修正任务失败: " + status.errorCode());
            }
            sleep(100);
        }
        throw new IllegalStateException("修正任务超时");
    }

    private void awaitJobTerminal(Long jobId) {
        long deadline = System.currentTimeMillis() + 60_000;
        while (System.currentTimeMillis() < deadline) {
            var status = validationJobService.getJob(jobId);
            if (status.status() == JobStatus.DONE || status.status() == JobStatus.PARTIAL
                    || status.status() == JobStatus.FAILED
                    || status.status() == JobStatus.CANCELLED) {
                return;
            }
            sleep(100);
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }
}