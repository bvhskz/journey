package com.journey.application;

import com.journey.domain.enums.JobStatus;
import com.journey.domain.enums.JobType;
import com.journey.infra.entity.ValidationJobEntity;
import com.journey.infra.entity.ValidationRunEntity;
import com.journey.infra.repository.ValidationJobRepository;
import com.journey.infra.repository.ValidationRunRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 修正任务执行期失败路径（评审 P1-2）。
 *
 * <p>不依赖修改生产代码来注入故障：直接把一条 {@code input_snapshot='[]'}（合法 JSON 但非对象）
 * 的源 run 与一条 REPAIR job 写入库，调用 {@link RepairJobRunner#runAsync} 驱动真实执行。
 * Runner 在 DATA 阶段解析快照后抛 {@code BizException(INTERNAL_ERROR)}，
 * 应走 {@code markFailed}：job 置 FAILED、errorCode=50001、不产出新 run、源 run 保持不变。
 *
 * <p>这覆盖了 4.8 任务卡“修正失败不产出新 run、错误码正确、旧 run 保留”的执行期分支；
 * HTTP 提交端到端故障注入仍需生产代码可注入引擎工厂，不在 4.8 范围。
 */
@SpringBootTest
@ActiveProfiles("mysql-it")
class RepairFailurePathIT {

    @Autowired
    private RepairJobRunner runner;
    @Autowired
    private ValidationJobRepository jobRepository;
    @Autowired
    private ValidationRunRepository runRepository;

    @Test
    void runnerFailureMarksJobFailedWithoutNewRun() throws Exception {
        long tripId = -91001L;
        LocalDateTime now = LocalDateTime.now(RepairJobService.BUSINESS_ZONE);

        ValidationRunEntity source = runRepository.save(new ValidationRunEntity(
                tripId, -1L, "1.0.0", "failure-path-config", "[]", now));
        Long sourceRunId = source.getId();
        Long jobId = jobRepository.save(new ValidationJobEntity(
                tripId, JobType.REPAIR, "failure-path-" + System.nanoTime(), now)).getId();

        try {
            runner.runAsync(jobId, tripId, sourceRunId);

            ValidationJobEntity job = awaitTerminal(jobId);
            assertThat(job.getStatus())
                    .as("执行期快照解析失败后任务必须置 FAILED")
                    .isEqualTo(JobStatus.FAILED);
            assertThat(job.getErrorCode())
                    .as("内部解析异常应映射 50001")
                    .isEqualTo("50001");

            assertThat(runRepository.findByJobId(jobId))
                    .as("修正失败不得产出新 run")
                    .isEmpty();

            ValidationRunEntity sourceAfter = runRepository.findById(sourceRunId).orElseThrow();
            assertThat(sourceAfter.getInputSnapshot()).isEqualTo("[]");
            assertThat(sourceAfter.getScore()).isNull();
            assertThat(sourceAfter.getStatus()).isNull();
        } finally {
            jobRepository.deleteById(jobId);
            runRepository.deleteById(sourceRunId);
        }
    }

    private ValidationJobEntity awaitTerminal(Long jobId) throws Exception {
        long deadline = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < deadline) {
            ValidationJobEntity job = jobRepository.findById(jobId).orElseThrow();
            if (job.getStatus() == JobStatus.FAILED || job.getStatus() == JobStatus.DONE
                    || job.getStatus() == JobStatus.PARTIAL || job.getStatus() == JobStatus.CANCELLED) {
                return job;
            }
            Thread.sleep(20);
        }
        throw new IllegalStateException("修正失败路径超时，jobId=" + jobId);
    }
}
