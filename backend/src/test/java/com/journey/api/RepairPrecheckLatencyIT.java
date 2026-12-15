package com.journey.api;

import com.journey.api.dto.JobAcceptedDto;
import com.journey.application.RepairJobService;
import com.journey.application.TripAppService;
import com.journey.application.TripItemAppService;
import com.journey.application.ValidationJobService;
import com.journey.domain.enums.JobStatus;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

import java.time.Duration;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 提交预检耗时实测（4.8 任务书 §2「联网预检耗时」）。
 *
 * <p><b>背景</b>：{@code RepairJobService.submit} 会用 {@code RepairPlanner.plan} 做
 * 「无可执行动作 → 42201」的预检（D-4.3 §2.2）。而 {@code plan} 内部会调
 * {@code IncrementalRevalidator.revalidate}，<b>开启联网规则时</b>可能触发外部调用。
 *
 * <p><b>本测试测什么</b>：
 * <ol>
 *   <li>本地 provider（联网开关全关）下的预检耗时 —— 这是 CI 与演示的基线</li>
 *   <li>预检本身不会把 202 响应拖到不可接受的程度</li>
 * </ol>
 *
 * <p><b>联网真实耗时无法在 CI 里测</b>（无 Key、无网络、且会烧配额）。
 * 因此这里给出<b>本地基线 + 阈值</b>，并在交接文档 §8.2 中记录
 * 「联网环境需 4.9 压测确认」，而不是假装测过。
 */
@SpringBootTest
@ActiveProfiles("mysql-it")
@TestPropertySource(properties = {
        "rules.switches.R1.1=false",
        "rules.switches.R1.2=false",
        "rules.switches.R2.1=false",
        "rules.switches.R2.2=false"
})
class RepairPrecheckLatencyIT {

    /**
     * 预检耗时上限（本地 provider）。
     *
     * <p>取 5 秒：足够宽松以避免 CI 抖动导致 flaky，又能拦住「预检误跑了整个引擎」
     * 这类量级错误（完整引擎在本地也只要几百毫秒，跑两次就该报警）。
     */
    private static final Duration PRECHECK_BUDGET = Duration.ofSeconds(5);

    @Autowired
    private TripAppService tripAppService;
    @Autowired
    private TripItemAppService tripItemAppService;
    @Autowired
    private ValidationJobService validationJobService;
    @Autowired
    private RepairJobService repairJobService;

    /**
     * 本地 provider 下，submit（含预检）必须在预算内返回 202。
     *
     * <p>同时打印实测耗时，作为交接文档里「本地基线」的数据来源。
     */
    @Test
    void precheckStaysWithinBudgetOnLocalProvider() throws Exception {
        Long tripId = createTwoDayTrip();
        Long runId = runValidationAndGetRunId(tripId);

        // 预热一次 JIT / Bean 初始化，避免首调用把类加载成本算进预检
        long warmupStart = System.nanoTime();
        JobAcceptedDto warmup = repairJobService.submit(tripId, runId);
        long warmupMs = (System.nanoTime() - warmupStart) / 1_000_000;
        awaitTerminal(warmup.jobId());

        // 另建行程做正式测量（避免同一 run 的 10 秒幂等直接命中而绕过预检）
        Long tripId2 = createTwoDayTrip();
        Long runId2 = runValidationAndGetRunId(tripId2);

        long start = System.nanoTime();
        JobAcceptedDto accepted = repairJobService.submit(tripId2, runId2);
        long elapsedMs = (System.nanoTime() - start) / 1_000_000;

        System.out.printf("[4.8] 预检耗时实测（本地 provider，联网开关全关）："
                + "submit 返回 202 用时 %d ms（预热 %d ms）%n", elapsedMs, warmupMs);

        assertThat(accepted.jobId()).isPositive();
        assertThat(Duration.ofMillis(elapsedMs))
                .as("submit（含 RepairPlanner 预检）在本地 provider 下应远快于 %s；实测 %d ms",
                        PRECHECK_BUDGET, elapsedMs)
                .isLessThan(PRECHECK_BUDGET);

        awaitTerminal(accepted.jobId());
    }

    // ---------------------------------------------------------------- 工具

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

    private void awaitTerminal(Long jobId) {
        long deadline = System.currentTimeMillis() + 60_000;
        while (System.currentTimeMillis() < deadline) {
            var s = validationJobService.getJob(jobId);
            if (s.status() == JobStatus.DONE || s.status() == JobStatus.FAILED
                    || s.status() == JobStatus.PARTIAL || s.status() == JobStatus.CANCELLED) {
                return;
            }
            sleep();
        }
    }

    private static void sleep() {
        try {
            Thread.sleep(50);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }
}