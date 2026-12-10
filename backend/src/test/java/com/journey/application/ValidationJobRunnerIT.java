package com.journey.application;

import com.journey.domain.enums.JobStage;
import com.journey.domain.enums.JobStatus;
import com.journey.infra.entity.ValidationJobEntity;
import com.journey.infra.entity.ValidationRunEntity;
import com.journey.infra.repository.ValidationFindingRepository;
import com.journey.infra.repository.ValidationJobRepository;
import com.journey.infra.repository.ValidationRunRepository;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.test.context.ActiveProfiles;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 校验任务链集成测试：需要真实 MySQL，<b>不进默认 CI 测试集</b>。
 *
 * <p>与切片测试、单元测试互补，覆盖只有真实容器才能验证的部分：
 * <ul>
 *   <li>⑧ {@code validation_run.score} 的 {@code SMALLINT} 映射（{@code ddl-auto=validate} 启动即校验）</li>
 *   <li>④ {@code TransactionTemplate} 事务边界：{@code finish} 的 run + findings + 终态同事务提交</li>
 *   <li>⑦ {@code FAILED} 终态可落库且带 errorCode</li>
 *   <li>契约 v2.0.1 日级 finding（{@code item_order_no=0}）能原样往返</li>
 * </ul>
 *
 * <p><b>如何执行</b>：
 * <pre>
 * cd backend
 * mvn test -Dtest=ValidationJobRunnerIT
 * </pre>
 * 连接参数取 {@code application-mysql-it.yml} 的默认值，可用环境变量覆盖。
 */
@Tag("mysql")
@SpringBootTest
@ActiveProfiles("mysql-it")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class ValidationJobRunnerIT {

    private static final long TRIP_ID = 9001L;

    @Autowired
    private ValidationJobRunner runner;

    @Autowired
    private ValidationJobRepository jobRepository;

    @Autowired
    private ValidationRunRepository runRepository;

    @Autowired
    private ValidationFindingRepository findingRepository;

    private Long newJob() {
        ValidationJobEntity job = jobRepository.save(new ValidationJobEntity(
                TRIP_ID, com.journey.domain.enums.JobType.VALIDATE, "it-hash",
                LocalDateTime.now(ValidationJobRunner.BUSINESS_ZONE)));
        return job.getId();
    }

    private static final String SNAPSHOT = """
            {"tripId":9001,"days":[{"dayNo":1,"items":[
              {"orderNo":1,"poiName":"陈家祠","durationSource":"fallback_rule"},
              {"orderNo":2,"poiName":"沙面","durationSource":"fallback_rule"}]}]}
            """;

    // ---------------------------------------------------------------- ④ 事务边界 + ⑧ score 映射

    @Test
    void finishWritesRunFindingsAndTerminalStateInOneTransaction() {
        Long jobId = newJob();

        // 直接调用 finish，验证 run + findings + 终态是否一并落库
        runner.finish(jobId, SNAPSHOT, List.of());

        ValidationJobEntity job = jobRepository.findById(jobId).orElseThrow();
        assertThat(job.getStatus()).isEqualTo(JobStatus.DONE);
        assertThat(job.getProgress()).isEqualTo(100);
        assertThat(job.getFinishedAt()).isNotNull();

        Optional<ValidationRunEntity> run = runRepository.findByJobId(jobId);
        assertThat(run).isPresent();
        // ⑧ score 为 SMALLINT：2.4 阶段恒为 null，能读写说明类型映射正确
        assertThat(run.get().getScore()).isNull();
        assertThat(run.get().getIterations()).isZero();
        assertThat(run.get().getInputSnapshot()).contains("陈家祠");
    }

    @Test
    void stageAdvancePersistsEachStep() {
        Long jobId = newJob();

        runner.markStage(jobId, JobStage.DATA, ValidationJobRunner.PROGRESS_DATA);
        ValidationJobEntity afterData = jobRepository.findById(jobId).orElseThrow();
        assertThat(afterData.getStatus()).isEqualTo(JobStatus.RUNNING);
        assertThat(afterData.getStage()).isEqualTo(JobStage.DATA);
        assertThat(afterData.getProgress()).isEqualTo(ValidationJobRunner.PROGRESS_DATA);

        runner.markStage(jobId, JobStage.LOCAL, ValidationJobRunner.PROGRESS_LOCAL);
        ValidationJobEntity afterLocal = jobRepository.findById(jobId).orElseThrow();
        assertThat(afterLocal.getStage()).isEqualTo(JobStage.LOCAL);
        assertThat(afterLocal.getProgress()).isEqualTo(ValidationJobRunner.PROGRESS_LOCAL);
    }

    // ---------------------------------------------------------------- ⑦ FAILED 终态

    @Test
    void markFailedPersistsErrorCodeAndTerminalState() {
        Long jobId = newJob();
        runner.markStage(jobId, JobStage.NETWORK, ValidationJobRunner.PROGRESS_NETWORK);

        runner.markFailed(jobId, "50001");

        ValidationJobEntity job = jobRepository.findById(jobId).orElseThrow();
        assertThat(job.getStatus()).isEqualTo(JobStatus.FAILED);
        assertThat(job.getErrorCode()).isEqualTo("50001");
        assertThat(job.isFinished()).isTrue();
        assertThat(job.getFinishedAt()).isNotNull();
        // FAILED 不生成报告
        assertThat(runRepository.findByJobId(jobId)).isEmpty();
    }

    @Test
    void fullAsyncRunReachesDoneAndWritesFindings() throws Exception {
        Long jobId = newJob();

        runner.runAsync(jobId, SNAPSHOT);

        // 异步执行：轮询等待终态（最长 10 秒）
        ValidationJobEntity job = null;
        for (int i = 0; i < 50; i++) {
            job = jobRepository.findById(jobId).orElseThrow();
            if (job.isFinished()) {
                break;
            }
            Thread.sleep(200);
        }

        assertThat(job).isNotNull();
        assertThat(job.getStatus()).isEqualTo(JobStatus.DONE);

        ValidationRunEntity run = runRepository.findByJobId(jobId).orElseThrow();
        // PlaceholderOrchestrator：1 天 × (1 条日级 + 2 条项级) = 3 条
        long count = findingRepository.countByRunId(run.getId());
        assertThat(count).isEqualTo(3);

        // 契约 v2.0.1：日级 finding 的 order_no 必须为 0，不能是 null
        boolean hasDayLevel = findingRepository
                .findByRunIdOrderByItemDayNoAscItemOrderNoAscIdAsc(run.getId()).stream()
                .anyMatch(f -> f.getItemDayNo() != null
                        && Integer.valueOf(0).equals(f.getItemOrderNo()));
        assertThat(hasDayLevel).isTrue();
    }
}