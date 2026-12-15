package com.journey.application;

import com.journey.domain.enums.JobStage;
import com.journey.domain.enums.JobStatus;
import com.journey.domain.enums.JobType;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;

/**
 * 校验任务链集成测试：需要真实 MySQL，<b>不进默认 CI 测试集</b>。
 *
 * <p>覆盖只有真实容器才能验证的部分：
 * <ul>
 *   <li>{@code ddl-auto=validate} 启动即校验（实体 ↔ 表结构一致性）</li>
 *   <li>{@code TransactionTemplate} 事务边界：{@code finish} 的 run + findings + 终态同事务</li>
 *   <li>{@code report_snapshot} / {@code datasource_versions} 落库</li>
 *   <li>人为异常落 FAILED + errorCode，且不生成 run</li>
 *   <li>阶段推进顺序 DATA → LOCAL → NETWORK → DONE</li>
 * </ul>
 *
 * <p><b>如何执行</b>：
 * <pre>
 * cd backend
 * $env:DB_URL = "jdbc:mysql://localhost:3307/journey?..."
 * $env:DB_PASSWORD = "&lt;your-db-password&gt;"
 * mvn test -Dtest=ValidationJobRunnerIT
 * </pre>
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

    /** 编排器用 mock 替代，便于构造异常与固定产物；真实引擎行为由 RuleSetOrchestratorTest 覆盖。 */
    @MockitoBean
    private ValidationOrchestrator orchestrator;

    private Long newJob() {
        ValidationJobEntity job = jobRepository.save(new ValidationJobEntity(
                TRIP_ID, JobType.VALIDATE, "it-hash",
                LocalDateTime.now(ValidationJobRunner.BUSINESS_ZONE)));
        return job.getId();
    }

    private static ValidationOutcome emptyOutcome() {
        return new ValidationOutcome(List.of(), Map.of("days", List.of()), Map.of("ruleset", "1.0.0"));
    }

    // ---------------------------------------------------------------- finish：事务与快照

    @Test
    void finishWritesRunSnapshotsAndTerminalStateInOneTransaction() {
        Long jobId = newJob();
        given(orchestrator.rulesetVersion()).willReturn("1.0.0");
        given(orchestrator.configHash()).willReturn("a".repeat(64));

        runner.finish(jobId, "{\"tripId\":9001}", emptyOutcome());

        ValidationJobEntity job = jobRepository.findById(jobId).orElseThrow();
        assertThat(job.getStatus()).isEqualTo(JobStatus.DONE);
        assertThat(job.getProgress()).isEqualTo(100);
        assertThat(job.getFinishedAt()).isNotNull();

        ValidationRunEntity run = runRepository.findByJobId(jobId).orElseThrow();
        // 2.7：报告快照与数据源版本必须落库
        assertThat(run.getReportSnapshot()).isNotNull().contains("days");
        assertThat(run.getDatasourceVersions()).isNotNull().contains("ruleset");
        // 阶段四 4.3（评审 P1-5）：普通校验 run 也写 score / status，
// 用 A 的 ScoringPolicy 与修正引擎同一口径；iterations 保持 0。
        assertThat(run.getScore())
                .as("普通校验也必须有评分（0–100）")
                .isNotNull()
                .isBetween(0, 100);
        assertThat(run.getStatus())
                .as("普通校验按是否存在 fail 判定收敛状态")
                .isNotNull();
        assertThat(run.getIterations()).isZero();
    }

    @Test
    void stageAdvancePersistsEachStepInOrder() {
        Long jobId = newJob();

        runner.markStage(jobId, JobStage.DATA, 5);
        ValidationJobEntity afterData = jobRepository.findById(jobId).orElseThrow();
        assertThat(afterData.getStatus()).isEqualTo(JobStatus.RUNNING);
        assertThat(afterData.getStage()).isEqualTo(JobStage.DATA);
        assertThat(afterData.getProgress()).isEqualTo(5);

        runner.markStage(jobId, JobStage.LOCAL, 40);
        ValidationJobEntity afterLocal = jobRepository.findById(jobId).orElseThrow();
        assertThat(afterLocal.getStage()).isEqualTo(JobStage.LOCAL);
        assertThat(afterLocal.getProgress()).isEqualTo(40);

        runner.markStage(jobId, JobStage.NETWORK, 75);
        ValidationJobEntity afterNetwork = jobRepository.findById(jobId).orElseThrow();
        assertThat(afterNetwork.getStage()).isEqualTo(JobStage.NETWORK);
        assertThat(afterNetwork.getProgress()).isEqualTo(75);
    }

    // ---------------------------------------------------------------- FAILED 路径

    @Test
    void markFailedPersistsErrorCodeAndTerminalState() {
        Long jobId = newJob();
        runner.markStage(jobId, JobStage.NETWORK, 75);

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
    void orchestratorExceptionMarksJobFailedWithoutRun() throws Exception {
        Long jobId = newJob();
        willThrow(new IllegalStateException("boom"))
                .given(orchestrator).validate(any(), any());

        runner.runAsync(jobId, "{\"tripId\":9001}");

        ValidationJobEntity job = null;
        for (int i = 0; i < 50; i++) {
            job = jobRepository.findById(jobId).orElseThrow();
            if (job.isFinished()) {
                break;
            }
            Thread.sleep(100);
        }

        assertThat(job).isNotNull();
        assertThat(job.getStatus()).isEqualTo(JobStatus.FAILED);
        assertThat(job.getErrorCode()).isEqualTo("50001");
        // 异常路径不写 run / findings
        assertThat(runRepository.findByJobId(jobId)).isEmpty();
    }

    // ---------------------------------------------------------------- 正常异步链路

    @Test
    void runAsyncStoresFindingsAndReportSnapshot() throws Exception {
        Long jobId = newJob();
        given(orchestrator.rulesetVersion()).willReturn("1.0.0");
        given(orchestrator.configHash()).willReturn("b".repeat(64));
        given(orchestrator.validate(any(), any())).willAnswer(inv -> {
            // 模拟编排器按真实步骤上报阶段
            com.journey.application.StageSink sink = inv.getArgument(1);
            sink.advance(JobStage.DATA, 5);
            sink.advance(JobStage.LOCAL, 40);
            sink.advance(JobStage.NETWORK, 75);
            return emptyOutcome();
        });

        runner.runAsync(jobId, "{\"tripId\":9001}");

        ValidationJobEntity job = null;
        for (int i = 0; i < 50; i++) {
            job = jobRepository.findById(jobId).orElseThrow();
            if (job.isFinished()) {
                break;
            }
            Thread.sleep(100);
        }
        assertThat(job).isNotNull();
        assertThat(job.getStatus()).isEqualTo(JobStatus.DONE);

        ValidationRunEntity run = runRepository.findByJobId(jobId).orElseThrow();
        assertThat(run.getReportSnapshot()).isNotNull();
        assertThat(run.getDatasourceVersions()).isNotNull();
        assertThat(findingRepository.countByRunId(run.getId())).isZero();
    }
}