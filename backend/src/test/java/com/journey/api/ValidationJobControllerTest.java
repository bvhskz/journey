package com.journey.api;

import com.journey.api.dto.JobAcceptedDto;
import com.journey.api.dto.JobStatusDto;
import com.journey.api.dto.ValidationSubmitReq;
import com.journey.api.error.BizException;
import com.journey.api.error.ErrorCode;
import com.journey.application.ValidationJobService;
import com.journey.domain.enums.JobStage;
import com.journey.domain.enums.JobStatus;
import com.journey.domain.enums.JobType;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 校验任务两个端点的切片测试。
 *
 * <ul>
 *   <li>{@code POST /api/trips/{id}/validate} —— 202 + jobId；40401 / 40901 / 42201</li>
 *   <li>{@code GET /api/validation-jobs/{jobId}} —— 200 + JobStatus；40401</li>
 * </ul>
 *
 * <p>六态与四阶段由 {@link ValidationJobService} / 异步执行器保证，切片测试只验证契约字段。
 */
@WebMvcTest(ValidationJobController.class)
class ValidationJobControllerTest {

    /** 用包装类型：eq(Long) 才能与 Controller 形参 Long 正确匹配。 */
    private static final Long TRIP_ID = 1L;
    private static final Long JOB_ID = 1L;

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private ValidationJobService validationJobService;

    private static JobStatusDto job(JobStatus status, JobStage stage, int progress,
                                    Long runId, String errorCode) {
        return new JobStatusDto(JOB_ID, JobType.VALIDATE, stage, status, progress,
                runId, "摘要", errorCode);
    }

    // ---------------------------------------------------------------- 提交

    @Test
    void submitReturns202WithJobId() throws Exception {
        given(validationJobService.submit(eq(TRIP_ID), nullable(Boolean.class)))
                .willReturn(new JobAcceptedDto(JOB_ID));

        mockMvc.perform(post("/api/trips/{id}/validate", TRIP_ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isAccepted())
                .andExpect(header().exists("X-Trace-Id"))
                .andExpect(jsonPath("$.status").value(0))
                .andExpect(jsonPath("$.message").value(""))
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.jobId").value(JOB_ID));
    }

    @Test
    void submitAcceptsMissingBodyAsForceFalse() throws Exception {
        given(validationJobService.submit(eq(TRIP_ID), eq(Boolean.FALSE)))
                .willReturn(new JobAcceptedDto(JOB_ID));

        // 契约：请求体可省略，省略等价于 force=false
        mockMvc.perform(post("/api/trips/{id}/validate", TRIP_ID))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.jobId").value(JOB_ID));
    }

    @Test
    void submitPassesForceFlag() throws Exception {
        given(validationJobService.submit(eq(TRIP_ID), eq(Boolean.TRUE)))
                .willReturn(new JobAcceptedDto(99L));

        mockMvc.perform(post("/api/trips/{id}/validate", TRIP_ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"force\": true}"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.jobId").value(99));
    }

    @Test
    void submitReturns40401WhenTripMissing() throws Exception {
        given(validationJobService.submit(eq(999L), nullable(Boolean.class)))
                .willThrow(new BizException(ErrorCode.NOT_FOUND, "行程不存在: 999"));

        mockMvc.perform(post("/api/trips/{id}/validate", 999L))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(40401))
                .andExpect(jsonPath("$.success").value(false));
    }

    @Test
    void submitReturns40901WhenJobAlreadyRunning() throws Exception {
        given(validationJobService.submit(eq(TRIP_ID), nullable(Boolean.class)))
                .willThrow(new BizException(ErrorCode.CONFLICT, "该行程已有运行中的校验任务"));

        mockMvc.perform(post("/api/trips/{id}/validate", TRIP_ID))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(40901));
    }

    @Test
    void submitReturns42201WhenTripHasNoItems() throws Exception {
        given(validationJobService.submit(eq(TRIP_ID), nullable(Boolean.class)))
                .willThrow(new BizException(ErrorCode.UNPROCESSABLE, "行程没有可校验的项目，请先添加行程项"));

        mockMvc.perform(post("/api/trips/{id}/validate", TRIP_ID))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.status").value(42201));
    }

    // ---------------------------------------------------------------- 轮询

    @Test
    void getJobReturnsQueuedStatus() throws Exception {
        given(validationJobService.getJob(JOB_ID))
                .willReturn(job(JobStatus.QUEUED, JobStage.DATA, 0, null, null));

        mockMvc.perform(get("/api/validation-jobs/{jobId}", JOB_ID))
                .andExpect(status().isOk())
                .andExpect(header().exists("X-Trace-Id"))
                .andExpect(jsonPath("$.status").value(0))
                .andExpect(jsonPath("$.data.jobId").value(JOB_ID))
                .andExpect(jsonPath("$.data.type").value("VALIDATE"))
                .andExpect(jsonPath("$.data.status").value("QUEUED"))
                .andExpect(jsonPath("$.data.stage").value("DATA"))
                .andExpect(jsonPath("$.data.progress").value(0))
                .andExpect(jsonPath("$.data.runId").doesNotExist())
                .andExpect(jsonPath("$.data.errorCode").doesNotExist());
    }

    @Test
    void getJobReturnsRunningWithStageAndProgress() throws Exception {
        given(validationJobService.getJob(JOB_ID))
                .willReturn(job(JobStatus.RUNNING, JobStage.LOCAL, 40, null, null));

        mockMvc.perform(get("/api/validation-jobs/{jobId}", JOB_ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("RUNNING"))
                .andExpect(jsonPath("$.data.stage").value("LOCAL"))
                .andExpect(jsonPath("$.data.progress").value(40));
    }

    @Test
    void getJobReturnsDoneWithRunId() throws Exception {
        given(validationJobService.getJob(JOB_ID))
                .willReturn(job(JobStatus.DONE, JobStage.DONE, 100, 7L, null));

        mockMvc.perform(get("/api/validation-jobs/{jobId}", JOB_ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("DONE"))
                .andExpect(jsonPath("$.data.stage").value("DONE"))
                .andExpect(jsonPath("$.data.progress").value(100))
                // 契约：runId 仅在完成后给出，可直接用于 GET /report
                .andExpect(jsonPath("$.data.runId").value(7));
    }

    @Test
    void getJobReturnsFailedWithErrorCode() throws Exception {
        given(validationJobService.getJob(JOB_ID))
                .willReturn(job(JobStatus.FAILED, JobStage.NETWORK, 75, null, "50001"));

        mockMvc.perform(get("/api/validation-jobs/{jobId}", JOB_ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("FAILED"))
                .andExpect(jsonPath("$.data.errorCode").value("50001"));
    }

    @Test
    void getJobReturns40401WhenMissing() throws Exception {
        given(validationJobService.getJob(999L))
                .willThrow(new BizException(ErrorCode.NOT_FOUND, "任务不存在: 999"));

        mockMvc.perform(get("/api/validation-jobs/{jobId}", 999L))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(40401));
    }
}