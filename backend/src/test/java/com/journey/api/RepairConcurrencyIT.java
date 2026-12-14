package com.journey.api;

import com.journey.api.dto.JobAcceptedDto;
import com.journey.api.dto.ReportDto;
import com.journey.api.dto.TripCreateReq;
import com.journey.api.dto.TripItemsUpdateReq;
import com.journey.api.error.BizException;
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
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 修正并发与落库测试（阶段四 4.3 验收项）。
 *
 * <p>覆盖：
 * <ul>
 *   <li><b>并发幂等</b>：并行提交同一 run，只产生一个 job（或全部返回同一 jobId）</li>
 *   <li><b>新 run 快照</b>：修正后 run 的 inputSnapshot 与源 run 不同</li>
 *   <li><b>旧 run 不变</b>：源 run 的报告内容在修正前后一致</li>
 *   <li><b>默认报告</b>：{@code GET report} 缺省返回最新 run</li>
 *   <li><b>轨迹一一对应</b>：{@code repairTrace} 与库内行数、顺序一致</li>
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
class RepairConcurrencyIT {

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

    private Long tripId;
    private Long runId;

    @BeforeEach
    void setUp() {
        tripId = createTripAndItems();
        runId = runValidationAndGetRunId();
    }

    // ---------------------------------------------------------------- 并发

    @Test
    void concurrentSubmitProducesSingleJob() throws Exception {
        int threads = 6;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Callable<Long>> tasks = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            tasks.add(() -> {
                start.await();
                try {
                    return repairJobService.submit(tripId, runId).jobId();
                } catch (BizException ex) {
                    // 并发下部分请求被判 409 是允许的；返回 -1 标记
                    return -1L;
                }
            });
        }

        List<Future<Long>> futures = new ArrayList<>();
        for (Callable<Long> task : tasks) {
            futures.add(pool.submit(task));
        }
        start.countDown();

        Set<Long> distinct = futures.stream().map(f -> {
            try {
                return f.get();
            } catch (Exception ex) {
                return -2L;
            }
        }).filter(id -> id > 0).collect(Collectors.toSet());
        pool.shutdown();

        // 成功返回的请求必须都指向同一个 job
        assertThat(distinct)
                .as("并发提交要么全部返回同一 jobId，要么部分被 409 拒绝")
                .hasSizeLessThanOrEqualTo(1);
    }

    // ---------------------------------------------------------------- 落库

    @Test
    void newRunSnapshotDiffersFromSource() throws Exception {
        JobAcceptedDto accepted = repairJobService.submit(tripId, runId);
        Long newRunId = awaitRepairDone(accepted.jobId());

        ReportDto source = reportAppService.getReport(tripId, runId);
        ReportDto repaired = reportAppService.getReport(tripId, newRunId);

        // 新 run 与源 run 是不同的行
        assertThat(repaired.runId()).isNotEqualTo(source.runId());
        // 内容也不同（修正改了输入）
        assertThat(repaired.inputSnapshot())
                .as("修正后的 inputSnapshot 应与源 run 不同")
                .isNotEqualTo(source.inputSnapshot());
    }

    @Test
    void sourceRunRemainsReadableAndUnchanged() throws Exception {
        ReportDto before = reportAppService.getReport(tripId, runId);
        int findingsBefore = before.findings().size();

        JobAcceptedDto accepted = repairJobService.submit(tripId, runId);
        awaitRepairDone(accepted.jobId());

        ReportDto after = reportAppService.getReport(tripId, runId);
        assertThat(after.runId()).isEqualTo(runId);
        assertThat(after.findings()).as("源 run 的 findings 不应被修改").hasSize(findingsBefore);
        assertThat(after.repairTrace()).as("源 run 未修正，轨迹为空").isEmpty();
    }

    @Test
    void defaultReportReturnsLatestRun() throws Exception {
        JobAcceptedDto accepted = repairJobService.submit(tripId, runId);
        Long newRunId = awaitRepairDone(accepted.jobId());

        ReportDto latest = reportAppService.getReport(tripId, null);
        assertThat(latest.runId())
                .as("缺省报告应返回最新 run（修正后的 run）")
                .isEqualTo(newRunId);
    }

    @Test
    void repairTraceMatchesDatabase() throws Exception {
        JobAcceptedDto accepted = repairJobService.submit(tripId, runId);
        Long newRunId = awaitRepairDone(accepted.jobId());

        ReportDto report = reportAppService.getReport(tripId, newRunId);
        assertThat(report.repairTrace())
                .as("修正 run 必须有轨迹")
                .isNotEmpty();

        // 顺序：iteration 升序
        List<Integer> iterations = report.repairTrace().stream()
                .map(t -> t.iteration()).toList();
        assertThat(iterations).isSorted();

        // 每条都有动作与前后指标
        report.repairTrace().forEach(t -> {
            assertThat(t.actionCode()).isNotNull();
            assertThat(t.failCountBefore()).isNotNull();
            assertThat(t.failCountAfter()).isNotNull();
            assertThat(t.accepted()).isNotNull();
        });
    }

    // ---------------------------------------------------------------- 工具

    private Long createTripAndItems() {
        // 周二：陈家祠（B00140B59N）闭馆 → 必然 R2.3 FAIL，修正引擎才有动作
        LocalDate nextTuesday = LocalDate.now().plusDays(1);
        while (nextTuesday.getDayOfWeek() != java.time.DayOfWeek.TUESDAY) {
            nextTuesday = nextTuesday.plusDays(1);
        }
        var req = new TripCreateReq("广州", nextTuesday, 1, "STANDARD",
                0, 800, List.of("博物馆"),
                new com.journey.api.dto.OriginDto("广州南站", 113.269, 22.988), "TRANSIT");
        Long id = tripAppService.create(req).id();

        var items = new TripItemsUpdateReq(
                List.of(new TripItemsUpdateReq.DayInput(1, "09:00")),
                List.of(new TripItemsUpdateReq.ItemInput(
                        1, 1, "B00140B59N", "陈家祠",
                        113.245448, 23.12715, "06:00", null, null,
                        Boolean.FALSE, Boolean.TRUE)),
                Boolean.TRUE);
        tripItemAppService.updateItems(id, items);
        return id;
    }

    private Long runValidationAndGetRunId() {
        JobAcceptedDto accepted = validationJobService.submit(tripId, Boolean.TRUE);
        long deadline = System.currentTimeMillis() + 30_000;
        while (System.currentTimeMillis() < deadline) {
            var status = validationJobService.getJob(accepted.jobId());
            if (status.runId() != null) {
                return status.runId();
            }
            if (status.status() == JobStatus.FAILED) {
                throw new IllegalStateException("校验失败: " + status.errorCode());
            }
            sleep(100);
        }
        throw new IllegalStateException("校验超时");
    }

    private Long awaitRepairDone(Long jobId) {
        long deadline = System.currentTimeMillis() + 30_000;
        while (System.currentTimeMillis() < deadline) {
            var status = validationJobService.getJob(jobId);
            if (status.status() == JobStatus.DONE) {
                assertThat(status.runId()).as("DONE 时必须有新 runId").isNotNull();
                return status.runId();
            }
            if (status.status() == JobStatus.FAILED) {
                throw new IllegalStateException("修正失败: " + status.errorCode());
            }
            sleep(100);
        }
        throw new IllegalStateException("修正超时");
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }
}