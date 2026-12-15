package com.journey.api;

import com.journey.api.dto.JobAcceptedDto;
import com.journey.application.RepairJobService;
import com.journey.application.TripAppService;
import com.journey.application.TripItemAppService;
import com.journey.application.ValidationJobService;
import com.journey.domain.enums.JobStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 修正端点的 HTTP 层契约测试（评审 P1-2）。
 *
 * <p>走真实 MockMvc，断言 <b>HTTP 状态码</b> 与统一响应体，
 * 覆盖集成测试无法验证的部分：
 * <ul>
 *   <li>缺 <code>runId</code> / 非法 runId → <b>HTTP 400 + 40001</b></li>
 *   <li>行程/运行不存在 → <b>HTTP 404 + 40401</b></li>
 *   <li>已有运行中任务 → <b>HTTP 409 + 40901</b></li>
 *   <li>无可执行动作 → <b>HTTP 422 + 42201</b></li>
 *   <li>成功 → <b>HTTP 202 + jobId</b></li>
 * </ul>
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("mysql-it")
@TestPropertySource(properties = {
        "rules.switches.R1.1=false",
        "rules.switches.R1.2=false",
        "rules.switches.R2.1=false",
        "rules.switches.R2.2=false"
})
class RepairEndpointHttpIT {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private TripAppService tripAppService;
    @Autowired
    private TripItemAppService tripItemAppService;
    @Autowired
    private ValidationJobService validationJobService;
    @Autowired
    private RepairJobService repairJobService;
    @Autowired
    private org.springframework.jdbc.core.JdbcTemplate jdbc;


    private Long tripId;
    private Long runId;

    @BeforeEach
    void setUp() {
        tripId = createTwoDayTrip();
        runId = runValidationAndGetRunId();
    }

    // ---------------------------------------------------------------- 40001

    @Test
    void missingRunIdReturns400() throws Exception {
        mockMvc.perform(post("/api/trips/" + tripId + "/repair")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(40001))
                .andExpect(jsonPath("$.success").value(false));
    }

    @Test
    void runIdZeroReturns400() throws Exception {
        mockMvc.perform(post("/api/trips/" + tripId + "/repair")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"runId\": 0}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(40001));
    }

    @Test
    void runIdNotANumberReturns400() throws Exception {
        mockMvc.perform(post("/api/trips/" + tripId + "/repair")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"runId\": \"abc\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(40001));
    }

    // ---------------------------------------------------------------- 40401

    @Test
    void tripNotFoundReturns404() throws Exception {
        mockMvc.perform(post("/api/trips/999999/repair")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"runId\": " + runId + "}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(40401));
    }

    @Test
    void runNotFoundReturns404() throws Exception {
        mockMvc.perform(post("/api/trips/" + tripId + "/repair")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"runId\": 999999}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(40401));
    }

    // ---------------------------------------------------------------- 202 成功

    @Test
    void validRequestReturns202WithJobId() throws Exception {
        mockMvc.perform(post("/api/trips/" + tripId + "/repair")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"runId\": " + runId + "}"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value(0))
                .andExpect(jsonPath("$.data.jobId").isNumber());
    }

    /** 10 秒内重复提交 → 仍 202，且返回同一个 jobId。 */
    @Test
    void repeatedSubmitWithin10sReturnsSameJobIdViaHttp() throws Exception {
        String body = "{\"runId\": " + runId + "}";
        var first = mockMvc.perform(post("/api/trips/" + tripId + "/repair")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isAccepted())
                .andReturn();
        Number firstJobId = com.jayway.jsonpath.JsonPath.read(
                first.getResponse().getContentAsString(), "$.data.jobId");

        mockMvc.perform(post("/api/trips/" + tripId + "/repair")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.jobId").value(firstJobId));
    }

    // ---------------------------------------------------------------- 40901

    @Test
    void activeJobReturns409() throws Exception {
        JobAcceptedDto running = validationJobService.submit(tripId, Boolean.TRUE);

        mockMvc.perform(post("/api/trips/" + tripId + "/repair")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"runId\": " + runId + "}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(40901));

        awaitJobTerminal(running.jobId());
    }

    // ---------------------------------------------------------------- 42201

    @Test
    void noExecutableActionReturns422() throws Exception {
        // 单日行程 + 周二闭馆：MOVE_TO_OPEN 没有相邻日可换 → 预检判「无可执行动作」
        Long singleDayTrip = createSingleDayTuesdayTrip();
        Long singleDayRun = runValidationAndGetRunId(singleDayTrip);

        mockMvc.perform(post("/api/trips/" + singleDayTrip + "/repair")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"runId\": " + singleDayRun + "}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.status").value(42201));
    }


    // ---------------------------------------------------------------- P1-B 补充

    /** HTTP 越权：run 属于别的行程 → 40401（不暴露 run 是否存在）。 */
    @Test
    void runBelongingToAnotherTripReturns404() throws Exception {
        Long otherTrip = createTwoDayTrip();
        Long otherRun = runValidationAndGetRunId(otherTrip);

        mockMvc.perform(post("/api/trips/" + tripId + "/repair")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"runId\": " + otherRun + "}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(40401));
    }

    /**
     * 10 秒内重复提交、且首个任务仍在 RUNNING → 仍返回同一 jobId。
     *
     * <p>契约规定「10 秒幂等」必须先于「已有运行中任务 → 409」，
     * 否则用户双击时会先撞 409 而不是拿到同一个任务。
     */
    @Test
    void repeatedSubmitWhileRunningReturnsSameJobId() throws Exception {
        String body = "{\"runId\": " + runId + "}";
        var first = mockMvc.perform(post("/api/trips/" + tripId + "/repair")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isAccepted())
                .andReturn();
        Number firstJobId = com.jayway.jsonpath.JsonPath.read(
                first.getResponse().getContentAsString(), "$.data.jobId");

        // 立即再提交一次：任务大概率仍在 QUEUED/RUNNING
        mockMvc.perform(post("/api/trips/" + tripId + "/repair")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.jobId").value(firstJobId));
    }

    /** 窗口外再次提交同一 run → 40901（该 run 已受理过修正）。 */
    @Test
    void resubmitAfterWindowReturns409() throws Exception {
        String body = "{\"runId\": " + runId + "}";
        var first = mockMvc.perform(post("/api/trips/" + tripId + "/repair")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isAccepted())
                .andReturn();
        Number firstJobId = com.jayway.jsonpath.JsonPath.read(
                first.getResponse().getContentAsString(), "$.data.jobId");

        // 等首个任务结束
        awaitJobTerminal(firstJobId.longValue());

        // 把创建时间回拨 20 秒，模拟超出 10 秒幂等窗口
        jdbc.update("UPDATE validation_job SET created_at = DATE_SUB(created_at, INTERVAL ? SECOND) "
                + "WHERE id = ?", 20, firstJobId.longValue());

        mockMvc.perform(post("/api/trips/" + tripId + "/repair")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(40901));
    }

    /** 同一行程的不同 run 各自可受理修正（幂等键按 runId 隔离）→ 202 + 新 jobId。 */
    @Test
    void differentRunReturns202() throws Exception {
        // 同一行程再跑一次校验，得到第二个 run
        Long secondRunId = runValidationAndGetRunId();
        assertThat(secondRunId).as("第二次校验应产生新 run").isNotEqualTo(runId);

        var first = mockMvc.perform(post("/api/trips/" + tripId + "/repair")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"runId\": " + runId + "}"))
                .andExpect(status().isAccepted())
                .andReturn();
        Number firstJobId = com.jayway.jsonpath.JsonPath.read(
                first.getResponse().getContentAsString(), "$.data.jobId");
        awaitJobTerminal(firstJobId.longValue());

        var second = mockMvc.perform(post("/api/trips/" + tripId + "/repair")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"runId\": " + secondRunId + "}"))
                .andExpect(status().isAccepted())
                .andReturn();
        Number secondJobId = com.jayway.jsonpath.JsonPath.read(
                second.getResponse().getContentAsString(), "$.data.jobId");
        assertThat(secondJobId.longValue())
                .as("不同 run 应产生不同的修正任务")
                .isNotEqualTo(firstJobId.longValue());
    }

    /** 修正任务失败（job FAILED）后，窗口外再次提交同一 run → 40901（同一 run 只受理一次）。 */
    @Test
    void failedRepairJobResubmitReturns409() throws Exception {
        String body = "{\"runId\": " + runId + "}";
        var first = mockMvc.perform(post("/api/trips/" + tripId + "/repair")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isAccepted())
                .andReturn();
        Number jobId = com.jayway.jsonpath.JsonPath.read(
                first.getResponse().getContentAsString(), "$.data.jobId");
        awaitJobTerminal(jobId.longValue());

        // 用 DB 将任务置为 FAILED 并回拨创建时间（模拟执行失败后的窗口外重试）
        jdbc.update("UPDATE validation_job SET status = 'FAILED', error_code = '50001', "
                + "created_at = DATE_SUB(created_at, INTERVAL ? SECOND) WHERE id = ?",
                20, jobId.longValue());
        assertThat(jdbc.queryForObject(
                "SELECT status FROM validation_job WHERE id = ?", String.class, jobId.longValue()))
                .isEqualTo("FAILED");

        mockMvc.perform(post("/api/trips/" + tripId + "/repair")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(40901));
    }

    // ---------------------------------------------------------------- 工具

    private Long createTwoDayTrip() {
        LocalDate nextTuesday = nextWeekday(java.time.DayOfWeek.TUESDAY);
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

    private Long createSingleDayTuesdayTrip() {
        LocalDate nextTuesday = nextWeekday(java.time.DayOfWeek.TUESDAY);
        Long id = tripAppService.create(new com.journey.api.dto.TripCreateReq(
                "广州", nextTuesday, 1, "STANDARD", 0, 800, List.of(),
                new com.journey.api.dto.OriginDto("广州南站", 113.269, 22.988), "TRANSIT")).id();
        tripItemAppService.updateItems(id, new com.journey.api.dto.TripItemsUpdateReq(
                List.of(new com.journey.api.dto.TripItemsUpdateReq.DayInput(1, "09:00")),
                List.of(new com.journey.api.dto.TripItemsUpdateReq.ItemInput(
                        1, 1, "B00140B59N", "陈家祠",
                        113.245448, 23.12715, "10:00", null, null,
                        Boolean.FALSE, Boolean.FALSE)),
                Boolean.TRUE));
        return id;
    }

    private static LocalDate nextWeekday(java.time.DayOfWeek target) {
        LocalDate date = LocalDate.now().plusDays(1);
        while (date.getDayOfWeek() != target) {
            date = date.plusDays(1);
        }
        return date;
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

    private void awaitJobTerminal(Long jobId) {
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
            Thread.sleep(100);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }
}