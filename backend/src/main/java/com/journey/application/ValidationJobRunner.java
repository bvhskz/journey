package com.journey.application;

import com.journey.api.dto.FindingDto;
import com.journey.api.dto.ItemRefDto;
import com.journey.api.error.ErrorCode;
import com.journey.domain.enums.JobStage;
import com.journey.domain.enums.JobStatus;
import com.journey.infra.entity.ValidationFindingEntity;
import com.journey.infra.entity.ValidationJobEntity;
import com.journey.infra.entity.ValidationRunEntity;
import com.journey.infra.repository.ValidationFindingRepository;
import com.journey.infra.repository.ValidationJobRepository;
import com.journey.infra.repository.ValidationRunRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 校验任务的异步执行器。
 *
 * <p><b>为什么单独成 Bean</b>：{@code @Async} 依赖 Spring AOP 代理，同一 Bean 内部
 * {@code this.runAsync(...)} 的调用不经过代理，注解会静默失效并退化为同步执行，
 * 导致 {@code POST /validate} 被校验耗时阻塞。把异步入口放在独立 Bean 中，
 * 由 {@link ValidationJobService} 跨 Bean 调用，代理才会生效。
 *
 * <p><b>为什么用 TransactionTemplate 而不是 @Transactional</b>：本类内部
 * {@code runAsync → execute → markStage/finish} 都是同类调用，{@code @Transactional}
 * 同样不经过代理而失效，导致阶段推进与终态写入不在事务内、{@code finish} 的三次写入
 * 非原子。改用 {@link TransactionTemplate} 显式包住写入，不依赖代理。
 */
@Component
public class ValidationJobRunner {

    private static final Logger log = LoggerFactory.getLogger(ValidationJobRunner.class);

    static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Shanghai");

    /** 进度节点：DATA 5% → LOCAL 40% → NETWORK 75% → DONE 100%。 */
    static final int PROGRESS_DATA = 5;
    static final int PROGRESS_LOCAL = 40;
    static final int PROGRESS_NETWORK = 75;

    /**
     * 每个阶段的模拟耗时（毫秒）。
     *
     * <p>占位编排器本身瞬间返回，若不加入阶段耗时，任务会在第一次轮询前就 DONE，
     * 六态与四阶段在外部完全不可观测。真实规则引擎（2.7）接入后，DATA/LOCAL/NETWORK
     * 各自有真实耗时，届时删除本常量与 {@code sleepQuietly} 调用即可。
     */
    static final long STAGE_DELAY_MILLIS = 600;

    private final ValidationJobRepository jobRepository;
    private final ValidationRunRepository runRepository;
    private final ValidationFindingRepository findingRepository;
    private final ValidationOrchestrator orchestrator;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;

    public ValidationJobRunner(ValidationJobRepository jobRepository,
                               ValidationRunRepository runRepository,
                               ValidationFindingRepository findingRepository,
                               ValidationOrchestrator orchestrator,
                               ObjectMapper objectMapper,
                               TransactionTemplate transactionTemplate) {
        this.jobRepository = jobRepository;
        this.runRepository = runRepository;
        this.findingRepository = findingRepository;
        this.orchestrator = orchestrator;
        this.objectMapper = objectMapper;
        this.transactionTemplate = transactionTemplate;
    }

    /**
     * 异步跑完整个任务链。异常一律转 FAILED，不抛回调用方。
     */
    @Async(com.journey.infra.config.AsyncConfig.VALIDATION_EXECUTOR)
    public void runAsync(Long jobId, String snapshot) {
        try {
            execute(jobId, snapshot);
        } catch (Exception ex) {
            log.error("Validation job {} failed", jobId, ex);
            markFailed(jobId, String.valueOf(ErrorCode.INTERNAL_ERROR.getCode()));
        }
    }

    private void execute(Long jobId, String snapshot) {
        // 阶段推进：DATA → LOCAL → NETWORK，每阶段末尾 sleep 让外部可观测
        markStage(jobId, JobStage.DATA, PROGRESS_DATA);
        sleepQuietly(STAGE_DELAY_MILLIS);

        markStage(jobId, JobStage.LOCAL, PROGRESS_LOCAL);
        sleepQuietly(STAGE_DELAY_MILLIS);

        markStage(jobId, JobStage.NETWORK, PROGRESS_NETWORK);
        sleepQuietly(STAGE_DELAY_MILLIS);

        List<FindingDto> findings = orchestrator.validate(snapshot);
        finish(jobId, snapshot, findings);
    }

    /** 阶段推进在独立事务中提交，避免长事务占住连接。 */
    void markStage(Long jobId, JobStage stage, int progress) {
        transactionTemplate.executeWithoutResult(status -> {
            ValidationJobEntity job = jobRepository.findById(jobId).orElse(null);
            if (job == null || job.isFinished()) {
                return;
            }
            if (job.getStatus() == JobStatus.QUEUED) {
                job.markRunning(stage, progress);
            } else {
                job.advance(stage, progress);
            }
            jobRepository.save(job);
            log.debug("Job {} -> {} {}%", jobId, stage, progress);
        });
    }

    /**
     * 写运行快照 + 全部发现 + 置终态，<b>同一事务</b>内完成，保证原子性。
     */
    void finish(Long jobId, String snapshot, List<FindingDto> findings) {
        transactionTemplate.executeWithoutResult(status -> {
            ValidationJobEntity job = jobRepository.findById(jobId).orElse(null);
            if (job == null || job.isFinished()) {
                return;
            }
            LocalDateTime now = LocalDateTime.now(BUSINESS_ZONE);

            ValidationRunEntity run = new ValidationRunEntity(
                    job.getTripId(),
                    jobId,
                    orchestrator.rulesetVersion(),
                    orchestrator.configHash(),
                    snapshot,
                    now);
            // 2.4 不评分：score 保持 null；修正未接入：status 保持 null
            ValidationRunEntity savedRun = runRepository.save(run);

            List<ValidationFindingEntity> entities = new ArrayList<>(findings.size());
            for (FindingDto finding : findings) {
                entities.add(toFindingEntity(savedRun.getId(), finding));
            }
            if (!entities.isEmpty()) {
                findingRepository.saveAll(entities);
            }

            job.markDone(now);
            jobRepository.save(job);
            log.info("Validation job {} finished, runId={}, findings={}",
                    jobId, savedRun.getId(), entities.size());
        });
    }

    /** 失败置终态。独立事务，确保异常路径也能落库。 */
    void markFailed(Long jobId, String errorCode) {
        transactionTemplate.executeWithoutResult(status ->
                jobRepository.findById(jobId).ifPresent(job -> {
                    if (!job.isFinished()) {
                        job.markFailed(errorCode, LocalDateTime.now(BUSINESS_ZONE));
                        jobRepository.save(job);
                        log.warn("Validation job {} marked FAILED, errorCode={}", jobId, errorCode);
                    }
                }));
    }

    /**
     * FindingDto → 实体。
     *
     * <p><b>itemRef 语义（契约 v2.0.1）</b>：
     * <ul>
     *   <li>项级规则：{@code itemRef = {dayNo, orderNo}}，orderNo 为 1–10</li>
     *   <li>日级规则：{@code itemRef = {dayNo, orderNo=0}}，0 表示作用于该天整体（如 R2.4），
     *       <b>必须落成 item_order_no = 0，不能写 null</b>，否则前端无法挂到当天</li>
     *   <li>trip 级规则：{@code itemRef = null}，两列均留空</li>
     * </ul>
     * 本方法只做透传：0 会被原样写入数据库。
     */
    private ValidationFindingEntity toFindingEntity(Long runId, FindingDto dto) {
        ItemRefDto ref = dto.itemRef();
        return new ValidationFindingEntity(
                runId,
                null,
                ref == null ? null : ref.dayNo(),
                ref == null ? null : ref.orderNo(),
                dto.ruleCode(),
                dto.ruleVersion() == null ? orchestrator.rulesetVersion() : dto.ruleVersion(),
                dto.level(),
                writeEvidence(dto.evidence()),
                dto.suggestion(),
                dto.penalty(),
                dto.capped(),
                dto.durationSource());
    }

    private String writeEvidence(Map<String, Object> evidence) {
        if (evidence == null || evidence.isEmpty()) {
            return "{}";
        }
        try {
            return objectMapper.writeValueAsString(evidence);
        } catch (JacksonException ex) {
            log.warn("Unable to serialize evidence, fallback to {}", "{}");
            return "{}";
        }
    }

    private static void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }
}