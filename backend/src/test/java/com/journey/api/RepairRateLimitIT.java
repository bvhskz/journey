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
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 修正端点剩余契约矩阵缺项（评审 P1-B）。
 *
 * <p>补齐第二轮评审指出的 6 个缺项：
 * <ol>
 *   <li><b>入站限流 → 42901</b>：把 {@code rate-limit.ip-per-minute} 压到 2，
 *       第 3 次请求必须被过滤器拦下</li>
 *   <li><b>HTTP 越权</b>：run 属于别的行程 → 40401（不暴露 run 是否存在）</li>
 *   <li><b>失败后再提交同 run → 40901</b>：同 run 已在窗口外受理过</li>
 *   <li><b>10 秒内重复且任务 RUNNING</b>：仍返回同一 jobId（幂等优先于 409）</li>
 * </ol>
 *
 * <p>限流用例单独一个类：它要改 {@code ip-per-minute}，会污染其它用例。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("mysql-it")
@TestPropertySource(properties = {
        "rules.switches.R1.1=false",
        "rules.switches.R1.2=false",
        "rules.switches.R2.1=false",
        "rules.switches.R2.2=false",
        // 入站限流压到 2 次/分钟，方便触发 42901
        "rate-limit.ip-per-minute=2"
})
class RepairRateLimitIT {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private TripAppService tripAppService;
    @Autowired
    private TripItemAppService tripItemAppService;
    @Autowired
    private ValidationJobService validationJobService;

    /**
     * 超过入站配额 → HTTP 429 + 42901。
     *
     * <p>同一个测试里连续打 {@code /api/trips/{id}/repair}，第 3 次必须被拦。
     */
    @Test
    void exceedingInboundQuotaReturns42901() throws Exception {
        Long tripId = createTwoDayTrip();
        Long runId = runValidationAndGetRunId(tripId);
        String path = "/api/trips/" + tripId + "/repair";
        String body = "{\"runId\": " + runId + "}";

        // 第 1 次：放行（可能 202 或被业务规则拒绝，都不该是 429）
        int first = mockMvc.perform(post(path)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andReturn().getResponse().getStatus();
        assertThat(first).as("第 1 次请求不应被限流").isNotEqualTo(429);

        // 第 2 次：放行
        int second = mockMvc.perform(post(path)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andReturn().getResponse().getStatus();
        assertThat(second).as("第 2 次请求不应被限流").isNotEqualTo(429);

        // 第 3 次：超出配额 → 42901
        mockMvc.perform(post(path)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.status").value(42901));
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
                Thread.sleep(100);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
        throw new IllegalStateException("校验超时");
    }
}