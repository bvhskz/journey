package com.journey.api;

import com.journey.api.dto.JobAcceptedDto;
import com.journey.application.RepairJobService;
import com.journey.application.TripAppService;
import com.journey.application.TripItemAppService;
import com.journey.application.ValidationJobService;
import com.journey.domain.enums.JobStage;
import com.journey.domain.enums.JobStatus;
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
 * 并发幂等：<b>首任务确实处于 RUNNING 时</b>重复提交仍返回同一 jobId（4.8 任务书 §1 最后一项）。
 *
 * <p><b>为什么需要专门的证据</b>：4.3 的 {@code repeatedSubmitWhileRunningReturnsSameJobId}
 * 是「立即重提」，任务可能还在 QUEUED 而没进入 RUNNING，无法证明幂等分支真的优先于
 * 409 分支。这里轮询等待 {@code status == RUNNING} 后才发起第二次提交。
 *
 * <p><b>不降级 + 3 次重试（评审 P2-3）</b>：本地修正执行窗口约几十毫秒，单次可能错过；
 * 每次尝试使用全新行程 + 全新校验 run，最多 3 次，全部未捕获到 RUNNING 则用例失败，
 * 不再以“普通幂等通过”掩盖缺少 RUNNING 证据。捕获到 RUNNING 后只读取当时采样到的
 * stage 作为日志，不再二次查询状态（消除“采样到 RUNNING 后刚好 DONE”的竞态）。
 *
 * <p>阶段推进顺序的严格验证见 {@code RepairJobRunnerStageIT}；（本用例不采样阶段序列，
 * 避免与 RUNNING 窗口竞争）。
 */
@SpringBootTest
@ActiveProfiles("mysql-it")
@TestPropertySource(properties = {
        "rules.switches.R1.1=false",
        "rules.switches.R1.2=false",
        "rules.switches.R2.1=false",
        "rules.switches.R2.2=false"
})
class RepairRunningIdempotencyIT {

    private static final int MAX_ATTEMPTS = 3;

    @Autowired
    private TripAppService tripAppService;
    @Autowired
    private TripItemAppService tripItemAppService;
    @Autowired
    private ValidationJobService validationJobService;
    @Autowired
    private RepairJobService repairJobService;
    @Autowired
    private JdbcTemplate jdbc;

    /**
     * 首任务处于 RUNNING 时重复提交 → 返回<b>同一 jobId</b>，且不新增 REPAIR 任务。
     */
    @Test
    void resubmitWhileFirstJobIsRunningReturnsSameJobId() throws Exception {
        boolean captured = false;
        Long capturedJobId = null;
        JobStage capturedStage = null;

        for (int attempt = 1; attempt <= MAX_ATTEMPTS && !captured; attempt++) {
            Long tripId = createTwoDayTrip();
            Long runId = runValidationAndGetRunId(tripId);

            JobAcceptedDto first = repairJobService.submit(tripId, runId);
            Long firstJobId = first.jobId();

            // 轮询到 RUNNING 即返回当时 stage（不再二次查询状态，避免竞态）
            JobStage runningStage = awaitRunning(firstJobId);
            if (runningStage == null) {
                System.out.println("[4.8] 第 " + attempt + " 次尝试未捕获 RUNNING"
                        + "（任务已进入终态），换新行程重试");
                awaitTerminal(firstJobId);
                continue;
            }

            Long jobsBefore = countRepairJobs(tripId);
            JobAcceptedDto second = repairJobService.submit(tripId, runId);

            assertThat(second.jobId())
                    .as("10 秒幂等必须优先于「已有 RUNNING 任务 → 409」")
                    .isEqualTo(firstJobId);
            assertThat(countRepairJobs(tripId))
                    .as("重复提交不得新增 REPAIR 任务")
                    .isEqualTo(jobsBefore);

            awaitTerminal(firstJobId);
            captured = true;
            capturedJobId = firstJobId;
            capturedStage = runningStage;
        }

        assertThat(captured)
                .as("必须在 %d 次尝试内捕获首任务处于 RUNNING 的状态作为幂等证据", MAX_ATTEMPTS)
                .isTrue();
        System.out.println("[4.8] 已捕获 RUNNING 证据：jobId=" + capturedJobId
                + " stage=" + capturedStage);
    }

    // ---------------------------------------------------------------- 工具

    /**
     * 轮询直到首任务进入 RUNNING（返回当时 stage），
     * 或任务在观测窗口内已进入终态（返回 null）。
     */
    private JobStage awaitRunning(Long jobId) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < deadline) {
            var s = validationJobService.getJob(jobId);
            if (s.status() == JobStatus.RUNNING) {
                return s.stage();
            }
            if (s.status() == JobStatus.DONE || s.status() == JobStatus.FAILED
                    || s.status() == JobStatus.PARTIAL || s.status() == JobStatus.CANCELLED) {
                return null;
            }
            Thread.sleep(1);
        }
        return null;
    }

    private long countRepairJobs(Long tripId) {
        Integer n = jdbc.queryForObject(
                "SELECT COUNT(*) FROM validation_job WHERE trip_id = ? AND type = 'REPAIR'",
                Integer.class, tripId);
        return n == null ? 0 : n;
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
            try {
                Thread.sleep(50);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
        throw new IllegalStateException("校验超时");
    }

    private void awaitTerminal(Long jobId) {
        long deadline = System.currentTimeMillis() + 60_000;
        while (System.currentTimeMillis() < deadline) {
            var s = validationJobService.getJob(jobId);
            if (s.status() == JobStatus.DONE || s.status() == JobStatus.FAILED
                    || s.status() == JobStatus.PARTIAL || s.status() == JobStatus.CANCELLED) {
                return;
            }
            try {
                Thread.sleep(10);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
