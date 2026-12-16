package com.journey.application;

import com.journey.api.dto.JobAcceptedDto;
import com.journey.api.error.BizException;
import com.journey.api.error.ErrorCode;
import com.journey.domain.enums.JobStatus;
import com.journey.domain.enums.JobType;
import com.journey.domain.enums.RunStatus;
import com.journey.infra.entity.TripEntity;
import com.journey.infra.entity.ValidationJobEntity;
import com.journey.infra.entity.ValidationRunEntity;
import com.journey.infra.repository.TripRepository;
import com.journey.infra.repository.ValidationJobRepository;
import com.journey.infra.repository.ValidationRunRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;

/**
 * 修正任务提交服务（阶段四 4.3）。
 *
 * <p><b>判定顺序是契约的一部分，不可调换</b>（见 {@code A-4.1-契约v4交接说明.md}）：
 * <ol>
 *   <li><b>40001</b>：请求校验（由 Controller 的 Bean Validation 完成）</li>
 *   <li><b>40401</b>：行程不存在；运行不存在；运行不属于该行程</li>
 *   <li><b>10 秒幂等</b>：同行程 + 同 runId 的已有 REPAIR 任务 → 直接返回原 jobId</li>
 *   <li><b>40901</b>：该行程已有 QUEUED/RUNNING 任务；或同一 run 已被受理过修正（窗口外）</li>
 *   <li><b>42201</b>：运行已收敛 / 没有可修正的 fail / 无可执行动作</li>
 * </ol>
 *
 * <p><b>为什么 404 必须先于 409</b>：runId 非法但仍返回「已有运行中任务」会误导调用方，
 * 让它以为是暂时冲突而重试。
 *
 * <p><b>为什么幂等必须先于 409</b>：同一 run 在 10 秒内重复点击（含任务仍在 RUNNING），
 * 应拿到同一个 jobId，而不是被判冲突。
 *
 * <p><b>「同一 run 只受理一次」的实现</b>：不新增表列，复用
 * {@code validation_job.input_hash}，值取 {@code sha256("REPAIR:{runId}")}，
 * 存在性查询显式限定 {@code type=REPAIR}。这样：
 * <ul>
 *   <li>窗口内重复 → 第 3 步命中，返回原 jobId</li>
 *   <li>窗口外重复 → 第 4 步用 {@code existsByTripIdAndTypeAndInputHash} 判定 → 40901</li>
 * </ul>
 */
@Service
public class RepairJobService {

    /** 阶段五 5.3：幂等窗等参数从配置读，支持 reload 后热生效。 */
    private final ConfigService configService;

    private static final Logger log = LoggerFactory.getLogger(RepairJobService.class);

    static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Shanghai");

    /** 幂等窗口：10 秒（与校验任务一致）。 */
    /** 默认幂等窗（秒）。实际值由 configService.idempotencyWindowSeconds() 提供。 */
    static final long DEFAULT_IDEMPOTENCY_WINDOW_SECONDS = 10;

    /** 当前幂等窗（秒），每次调用按当前配置取，支持热生效。 */
    private long idempotencyWindowSeconds() {
        return configService == null
                ? DEFAULT_IDEMPOTENCY_WINDOW_SECONDS
                : configService.idempotencyWindowSeconds();
    }

    /** 视为「运行中」的状态，用于 40901 判定。 */
    private static final Set<JobStatus> ACTIVE_STATUSES =
            EnumSet.of(JobStatus.QUEUED, JobStatus.RUNNING);

    private final TripRepository tripRepository;
    private final ValidationRunRepository runRepository;
    private final ValidationJobRepository jobRepository;
    private final RepairJobRunner repairRunner;
    /** 建任务 / 冲突读回的独立事务 Bean（见 RepairJobCreator 注释）。 */
    private final RepairJobCreator repairJobCreator;

    public RepairJobService(TripRepository tripRepository,
                            ValidationRunRepository runRepository,
                            ValidationJobRepository jobRepository,
                            RepairJobRunner repairRunner,
                            RepairJobCreator repairJobCreator,
                            ConfigService configService) {
        this.tripRepository = tripRepository;
        this.runRepository = runRepository;
        this.jobRepository = jobRepository;
        this.repairRunner = repairRunner;
        this.repairJobCreator = repairJobCreator;
        this.configService = configService;
    }

    /**
     * 提交修正任务，立即返回 {@code {jobId}}；HTTP 状态由 Controller 置为 202。
     *
     * @param tripId 路径中的行程 ID
     * @param runId  请求体中的源运行 ID（已由 Bean Validation 保证非空且 ≥1）
     */
    @Transactional
    public JobAcceptedDto submit(Long tripId, Long runId) {
        // ---------- ① 40401：行程 / 运行存在性与归属 ----------
        TripEntity trip = tripRepository.findById(tripId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "行程不存在: " + tripId));

        ValidationRunEntity run = runRepository.findByIdAndTripId(runId, tripId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND,
                        "运行不存在或不属于该行程: runId=" + runId + ", tripId=" + tripId));

        String inputHash = repairInputHash(runId);

        // ---------- ② 10 秒幂等：必须早于 409 ----------
        //
        // 同一 run 在窗口内重复提交（即使上一次任务仍在 RUNNING）返回原 jobId，
        // 而不是 409——这是前端重复点击的正常场景。
        LocalDateTime since = LocalDateTime.now(BUSINESS_ZONE)
                .minusSeconds(idempotencyWindowSeconds());
        ValidationJobEntity reusable = jobRepository
                .findFirstByTripIdAndTypeAndInputHashAndCreatedAtAfterOrderByIdDesc(
                        tripId, JobType.REPAIR, inputHash, since)
                .orElse(null);
        if (reusable != null) {
            log.info("Repair job reused id={} tripId={} runId={} (idempotent within {}s)",
                    reusable.getId(), tripId, runId, idempotencyWindowSeconds());
            return new JobAcceptedDto(reusable.getId());
        }

        // ---------- ③ 40901：冲突 ----------
        if (jobRepository.existsByTripIdAndStatusIn(tripId, ACTIVE_STATUSES)) {
            throw new BizException(ErrorCode.CONFLICT, "该行程已有运行中的校验或修正任务");
        }
        // 窗口外重复受理同一 run → 40901。
        // 契约要求「同一 run 只受理一次」：修正失败后必须重新校验生成新 run 才能再修正，
        // 否则会在同一份失败状态上反复空转。
        if (jobRepository.existsByTripIdAndTypeAndInputHash(tripId, JobType.REPAIR, inputHash)) {
            throw new BizException(ErrorCode.CONFLICT,
                    "该运行已受理过修正，请重新校验生成新运行后再修正");
        }

        // ---------- ④ 42201：运行内容是否可修正 ----------
        assertRepairable(runId, run);

        // ---------- 建任务 ----------
        //
        // 并发保护：判定链是「先查幂等 → 再建任务」，多个线程可能在同一步
        // 都通过查询、各自建 job。V9 的唯一索引负责最终裁决。
        //
        // 【关键】冲突后的处理必须在独立事务里做：
        // saveAndFlush 撞唯一冲突后，当前 Hibernate session 已不可用，
        // 继续查询或在提交时 flush 都会报
        //   AssertionFailure: Entry for instance ... has a null identifier
        // 所以交给 RepairJobCreator（REQUIRES_NEW）：建任务一个独立事务，
        // 读回已有 job 另一个独立事务，两者与外层无共享 session。
        Long jobId;
        try {
            jobId = repairJobCreator.create(tripId, inputHash);
        } catch (DataIntegrityViolationException ex) {
            Long existingId = repairJobCreator
                    .findExistingId(tripId, inputHash,
                            LocalDateTime.now(BUSINESS_ZONE).minusDays(1))
                    .orElse(null);
            if (existingId == null) {
                throw ex;
            }
            log.info("Repair job concurrent submit collapsed into existing id={} tripId={} runId={}",
                    existingId, tripId, runId);
            return new JobAcceptedDto(existingId);
        }

        // 事务提交后再启动异步执行：否则后台线程可能先于提交执行而查不到任务。
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    repairRunner.runAsync(jobId, tripId, runId);
                }
            });
        } else {
            repairRunner.runAsync(jobId, tripId, runId);
        }

        return new JobAcceptedDto(jobId);
    }

    /**
     * 校验运行是否可修正；不可修正抛 42201。
     *
     * <p>三类不满足（契约 §1）：
     * <ul>
     *   <li>运行已收敛（{@code status=CONVERGED}）——再修正没有意义</li>
     *   <li>没有可修正的 fail——全部 PASS</li>
     *   <li>有 fail 但没有可执行动作——全部是 UNKNOWN 或仅建议类动作</li>
     * </ul>
     *
     * <p><b>注意</b>：具体「有没有可执行动作」由修正引擎在运行时判定（需要 Planner 规划）。
     * 这里先做前两项的快速判定，把明显不可修正的情况挡在任务创建之前；
     * 第三项留到 Runner 里由引擎返回 {@code noActionAvailable} 后置 42201 语义的 FAILED。
     */
    void assertRepairable(Long runId, ValidationRunEntity run) {
        if (run.getStatus() == RunStatus.CONVERGED) {
            throw new BizException(ErrorCode.UNPROCESSABLE,
                    "该运行已收敛，没有可修正的问题");
        }
        // fail 数由 findings 统计；契约要求「没有可修正的 fail」时 42201
        // 用 A 的 ScoringPolicy 口径判定（WARN/FAIL 计分，UNKNOWN/NA 不计）
        if (!repairRunner.hasRepairableFails(runId)) {
            throw new BizException(ErrorCode.UNPROCESSABLE,
                    "该运行没有可修正的校验失败项");
        }
        // 契约第 5 步的「无可执行动作」也归 42201：用 A 的 RepairPlanner 预规划一次
        // （只规划不执行），避免任务受理后才以 NO_ACTION 结束。
        if (!repairRunner.hasExecutableAction(runId)) {
            throw new BizException(ErrorCode.UNPROCESSABLE,
                    "该运行没有可执行的修正动作");
        }
    }

    /**
     * 修正任务的幂等哈希：{@code sha256("REPAIR:{runId}")}。
     *
     * <p>与校验任务的 {@code sha256(快照)} 区分开，且带上类型前缀，
     * 避免两种任务的哈希空间重叠。
     */
    static String repairInputHash(Long runId) {
        return ValidationJobService.sha256("REPAIR:" + runId);
    }
}