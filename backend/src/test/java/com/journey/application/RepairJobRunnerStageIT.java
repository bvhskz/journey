package com.journey.application;

import com.journey.domain.enums.JobStage;
import com.journey.domain.enums.JobStatus;
import com.journey.domain.enums.JobType;
import com.journey.infra.entity.ValidationJobEntity;
import com.journey.infra.repository.ValidationJobRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 修正任务的<b>阶段推进语义</b>（评审 P1-1）。
 *
 * <p><b>为什么要单独一个测试</b>：集成测试里 LOCAL 阶段只做一次
 * {@code validation_finding} 查询，与紧随其后的 {@code markStage(NETWORK)}
 * 间隔小于 1ms，<b>外部轮询永远采样不到</b>。所以「阶段序列一次不跳过」
 * 无法通过轮询验证，必须直接对 {@code markStage} 断言。
 *
 * <p>本类与 {@code RepairRunningIdempotencyIT} 互补：
 * <ul>
 *   <li>本类（单元/轻集成）：证明 {@code markStage} 每次调用都正确落库、进度正确</li>
 *   <li>集成用例：证明真实修正链路确实会推进到 DATA / NETWORK / DONE</li>
 * </ul>
 */
@SpringBootTest
@ActiveProfiles("mysql-it")
class RepairJobRunnerStageIT {

    /** 与 RepairJobRunner 里的 PROGRESS_* 常量一致。 */
    private static final int PROGRESS_DATA = 5;
    private static final int PROGRESS_LOCAL = 40;
    private static final int PROGRESS_NETWORK = 75;

    @Autowired
    private RepairJobRunner runner;
    @Autowired
    private ValidationJobRepository jobRepository;

    /**
     * 按 DATA → LOCAL → NETWORK 依次推进，每一步都落库且进度正确。
     *
     * <p>这正是 {@code RepairJobRunner.execute()} 的前三步，顺序与进度都必须对齐。
     */
    @Test
    void markStagePersistsEachRepairStageInOrder() {
        Long jobId = newRepairJob();

        // QUEUED 起步
        ValidationJobEntity queued = jobRepository.findById(jobId).orElseThrow();
        assertThat(queued.getStatus()).isEqualTo(JobStatus.QUEUED);
        assertThat(queued.getType()).isEqualTo(JobType.REPAIR);

        // ---- DATA ----
        runner.markStage(jobId, JobStage.DATA, PROGRESS_DATA);
        ValidationJobEntity afterData = jobRepository.findById(jobId).orElseThrow();
        assertThat(afterData.getStatus())
                .as("第一个阶段调用应把 QUEUED 转为 RUNNING")
                .isEqualTo(JobStatus.RUNNING);
        assertThat(afterData.getStage()).isEqualTo(JobStage.DATA);
        assertThat(afterData.getProgress()).isEqualTo(PROGRESS_DATA);

        // ---- LOCAL（关键：证明它确实会被写入，只是外部观测不到）----
        runner.markStage(jobId, JobStage.LOCAL, PROGRESS_LOCAL);
        ValidationJobEntity afterLocal = jobRepository.findById(jobId).orElseThrow();
        assertThat(afterLocal.getStage())
                .as("LOCAL 阶段必须能被 markStage 写入（集成测试观测不到是采样问题）")
                .isEqualTo(JobStage.LOCAL);
        assertThat(afterLocal.getProgress()).isEqualTo(PROGRESS_LOCAL);
        assertThat(afterLocal.getStatus()).isEqualTo(JobStatus.RUNNING);

        // ---- NETWORK ----
        runner.markStage(jobId, JobStage.NETWORK, PROGRESS_NETWORK);
        ValidationJobEntity afterNetwork = jobRepository.findById(jobId).orElseThrow();
        assertThat(afterNetwork.getStage()).isEqualTo(JobStage.NETWORK);
        assertThat(afterNetwork.getProgress()).isEqualTo(PROGRESS_NETWORK);
        assertThat(afterNetwork.getStatus()).isEqualTo(JobStatus.RUNNING);

        // 清理
        jobRepository.deleteById(jobId);
    }

    /**
     * 已完成的任务不再接受阶段推进（{@code isFinished()} 短路）。
     *
     * <p>防止「任务结束后又被 markStage 改回 RUNNING」这类回归。
     */
    @Test
    void finishedJobIgnoresFurtherStageAdvance() {
        Long jobId = newRepairJob();
        runner.markStage(jobId, JobStage.DATA, PROGRESS_DATA);
        runner.markFailed(jobId, "50001");

        ValidationJobEntity failed = jobRepository.findById(jobId).orElseThrow();
        assertThat(failed.getStatus()).isEqualTo(JobStatus.FAILED);

        // 再推进阶段应被忽略
        runner.markStage(jobId, JobStage.NETWORK, PROGRESS_NETWORK);

        ValidationJobEntity stillFailed = jobRepository.findById(jobId).orElseThrow();
        assertThat(stillFailed.getStatus())
                .as("已完成的任务不应被 markStage 改回 RUNNING")
                .isEqualTo(JobStatus.FAILED);
        assertThat(stillFailed.getStage())
                .as("已完成任务的阶段不应被改写")
                .isEqualTo(failed.getStage());

        jobRepository.deleteById(jobId);
    }

    private Long newRepairJob() {
        ValidationJobEntity job = new ValidationJobEntity(
                -1L, JobType.REPAIR, "stage-it-" + System.nanoTime(), LocalDateTime.now());
        return jobRepository.save(job).getId();
    }
}