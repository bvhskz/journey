package com.journey.application;

import com.journey.api.dto.FindingDto;
import com.journey.api.dto.ItemRefDto;
import com.journey.api.error.BizException;
import com.journey.api.error.ErrorCode;
import com.journey.domain.validation.model.Finding;
import com.journey.domain.enums.RunStatus;
import com.journey.domain.validation.repair.RepairMetrics;
import com.journey.domain.validation.repair.ScoringPolicy;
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
 * {@code this.runAsync(...)} 的调用不经过代理，注解会静默失效并退化为同步执行。
 *
 * <p><b>为什么用 TransactionTemplate 而不是 @Transactional</b>：本类内部
 * {@code runAsync → execute → markStage/finish} 都是同类调用，{@code @Transactional}
 * 同样不经过代理而失效，导致阶段推进与终态写入不在事务内、{@code finish} 的多次写入非原子。
 *
 * <p><b>2.7 变化</b>：
 * <ul>
 *   <li>删除 {@code STAGE_DELAY_MILLIS} 与 {@code sleepQuietly}，阶段由真实步骤推进</li>
 *   <li>阶段推进改为通过 {@link StageSink} 回调，由编排器在解析 / 调度 / 判定完成后上报</li>
 *   <li>{@code finish} 同时写 {@code report_snapshot} 与 {@code datasource_versions}</li>
 *   <li>异常统一落 FAILED：{@code BizException} 用其错误码，其它用 50001；不写 run / findings</li>
 * </ul>
 */
@Component
public class ValidationJobRunner {

    private static final Logger log = LoggerFactory.getLogger(ValidationJobRunner.class);

    static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Shanghai");

    /** 终态进度：DONE 置 100。 */
    static final int PROGRESS_DONE = 100;

    private final ValidationJobRepository jobRepository;
    private final ValidationRunRepository runRepository;
    private final ValidationFindingRepository findingRepository;
    private final ValidationOrchestrator orchestrator;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;
    /** 评分口径（A 的 4.5），与修正引擎共用，保证两次运行可比。 */
    /**
     * 用 Provider 而不是注入 ScoringPolicy 单例：
     * 单例在 Spring 启动时就固定了封顶值，reload 后不生效
     * （PR #48 二次复审阻塞项 2）。
     */
    private final ScoringPolicyProvider scoringPolicyProvider;

    public ValidationJobRunner(ValidationJobRepository jobRepository,
                               ValidationRunRepository runRepository,
                               ValidationFindingRepository findingRepository,
                               ValidationOrchestrator orchestrator,
                               ObjectMapper objectMapper,
                               TransactionTemplate transactionTemplate,
                               ScoringPolicyProvider scoringPolicyProvider) {
        this.jobRepository = jobRepository;
        this.runRepository = runRepository;
        this.findingRepository = findingRepository;
        this.orchestrator = orchestrator;
        this.objectMapper = objectMapper;
        this.transactionTemplate = transactionTemplate;
        this.scoringPolicyProvider = scoringPolicyProvider;
    }

    /**
     * 异步跑完整个任务链。异常一律转 FAILED，不抛回调用方。
     */
    @Async(com.journey.infra.config.AsyncConfig.VALIDATION_EXECUTOR)
    public void runAsync(Long jobId, String snapshot) {
        try {
            execute(jobId, snapshot);
        } catch (BizException ex) {
            log.warn("Validation job {} failed with business error: {}", jobId, ex.getMessage());
            markFailed(jobId, String.valueOf(ex.getErrorCode().getCode()));
        } catch (Exception ex) {
            log.error("Validation job {} failed", jobId, ex);
            markFailed(jobId, String.valueOf(ErrorCode.INTERNAL_ERROR.getCode()));
        }
    }

    private void execute(Long jobId, String snapshot) {
        // 编排器按真实步骤回调 advance(DATA 5 → LOCAL 40 → NETWORK 75)
        StageSink sink = (stage, progress) -> markStage(jobId, stage, progress);
        ValidationOutcome outcome = orchestrator.validate(snapshot, sink);
        finish(jobId, snapshot, outcome);
    }

    /** 阶段推进在独立事务中提交，避免长事务占住连接，同时保证轮询可见。 */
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
     * 写输入快照 + 报告快照 + 数据源版本 + 全部 findings + 终态，<b>同一事务</b>内完成。
     */
    void finish(Long jobId, String snapshot, ValidationOutcome outcome) {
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
            run.setReportSnapshot(writeJson(outcome.reportSnapshot()));
            run.setDatasourceVersions(writeJson(outcome.datasourceVersions()));

            // 阶段四 4.3（评审 P1-5 / P1-A）：普通校验 run 也写 score / status，
            // 并且把封顶标记（capped）回填到落库的 findings。
            //
            // 契约 v4 Report 描述：score = round(clamp(100 − ΣcappedPenalty, 0, 100))，
            // status = 是否存在 fail → CONVERGED / NOT_CONVERGED。
            //
            // 【为什么必须先 applyCaps 再算分/落库】
            // ScoringPolicy.metrics() 内部会按 cap 规则（同规则同日最多 N 条计分）
            // 自行封顶来算 score，但它【不改动传入的 findings】。若直接把未封顶的
            // findings 落库，会出现「分数按封顶后算，findings[].capped 却全是 false」
            // 的不一致——C 的 4.7 报告页要按 capped 标注「已封顶」，会拿不到正确标记。
            //
            // 所以统一走：
            //   applyCaps(原始 findings) → 得到带 capped 标记的列表
            //   → 该列表既用于落库、也用于 metrics 算分
            // 与 A 的修正引擎（RepairEngine 内部同样先 applyCaps）完全同口径。
            //
            // 为什么必须在 4.3 接入：C 的 4.7 要在报告页展示「修正前后对比」，
            // 没有基线 run 的 score/status 就无法对比，不能留成无主项。
            List<Finding> domainFindings = scoringPolicyProvider.scoringPolicyNow().applyCaps(
                    outcome.findings().stream()
                            .map(ValidationJobRunner::toDomainFinding)
                            .toList());
            RepairMetrics metrics = scoringPolicyProvider.scoringPolicyNow().metrics(domainFindings);
            run.setScore(metrics.score());
            run.setStatus(metrics.failCount() == 0
                    ? RunStatus.CONVERGED : RunStatus.NOT_CONVERGED);
            run.setIterations(0);
            ValidationRunEntity savedRun = runRepository.save(run);

            // 落库用 applyCaps 之后的列表（capped 已回填），保证与 score 自洽
            List<ValidationFindingEntity> entities = new ArrayList<>(domainFindings.size());
            for (Finding finding : domainFindings) {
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

    /** 失败置终态。独立事务，确保异常路径也能落库；不写 run / findings。 */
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
     */
    /**
     * {@link FindingDto} → 领域 {@link Finding}。
     *
     * <p>只用于喂给 {@link com.journey.domain.validation.repair.ScoringPolicy} 算分；
     * 落库仍走 {@link #toFindingEntity}，两条路径互不影响。
     */
    static Finding toDomainFinding(FindingDto dto) {
        ItemRefDto ref = dto.itemRef();
        com.journey.domain.validation.model.ItemRef itemRef = ref == null ? null
                : new com.journey.domain.validation.model.ItemRef(ref.dayNo(), ref.orderNo());
        return new Finding(
                itemRef,
                dto.ruleCode(),
                dto.ruleVersion(),
                dto.level(),
                dto.evidence() == null ? java.util.Map.of() : dto.evidence(),
                dto.suggestion(),
                dto.penalty() == null ? 0 : dto.penalty(),
                Boolean.TRUE.equals(dto.capped()),
                dto.durationSource());
    }

    /**
     * 领域 {@link Finding} → 实体。
     *
     * <p>用于 4.3 之后「先 applyCaps 再落库」的路径：capped 标记由
     * {@link com.journey.domain.validation.repair.ScoringPolicy#applyCaps} 回填，
     * 与算分所用的列表是同一份，保证 findings[].capped 与 score 自洽（评审 P1-A）。
     */
    private ValidationFindingEntity toFindingEntity(Long runId, Finding finding) {
        com.journey.domain.validation.model.ItemRef ref = finding.itemRef();
        // 实体字段是 RuleCode 枚举（列上挂了 RuleCodeConverter，落库为契约字符串如 R2.3），
        // 所以这里直接传枚举，不要再转 String。
        String ruleVersion = finding.ruleVersion() == null
                ? orchestrator.rulesetVersion() : finding.ruleVersion();
        return new ValidationFindingEntity(
                runId,
                null,
                ref == null ? null : ref.dayNo(),
                ref == null ? null : ref.orderNo(),
                finding.ruleCode(),
                ruleVersion,
                finding.level(),
                writeEvidence(finding.evidence()),
                finding.suggestion(),
                finding.penalty(),
                finding.capped(),
                finding.durationSource());
    }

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
        return writeJson(evidence);
    }

    /** 序列化为 JSON 文本；空值退化为 {@code "{}"}，避免 NOT NULL 列写 null。 */
    private String writeJson(Map<String, Object> value) {
        if (value == null || value.isEmpty()) {
            return "{}";
        }
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JacksonException ex) {
            log.warn("Unable to serialize json payload, fallback to {}", "{}");
            return "{}";
        }
    }
}