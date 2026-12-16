package com.journey.application;

import com.journey.api.dto.FindingDto;
import com.journey.api.dto.ItemRefDto;
import com.journey.domain.enums.JobStage;
import com.journey.domain.enums.JobStatus;
import com.journey.domain.enums.RuleCode;
import com.journey.domain.enums.FindingLevel;
import com.journey.domain.validation.model.Finding;
import com.journey.domain.validation.model.ItemRef;
import com.journey.domain.validation.model.TripInput;
import com.journey.domain.validation.repair.RepairEngine;
import com.journey.domain.validation.repair.RepairOutcome;
import com.journey.domain.validation.repair.RepairTrace;
import com.journey.infra.entity.RepairTraceEntity;
import com.journey.infra.entity.ValidationFindingEntity;
import com.journey.infra.entity.ValidationJobEntity;
import com.journey.infra.entity.ValidationRunEntity;
import com.journey.infra.repository.RepairTraceRepository;
import com.journey.infra.repository.ValidationFindingRepository;
import com.journey.infra.repository.ValidationJobRepository;
import com.journey.infra.repository.ValidationRunRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 修正任务的异步执行器（阶段四 4.3）。
 *
 * <p><b>职责边界（与 A 的 4.4/4.5 严格分工）</b>：
 * <ul>
 *   <li><b>A 负责</b>：规划动作、执行动作、增量重校验、字典序接受/回滚、评分、stateHash
 *       （{@link RepairEngine#repair} 一次调用全部完成）</li>
 *   <li><b>D 负责</b>：准备输入（基线 TripInput + 基线 findings）、驱动阶段推进、
 *       把 {@link RepairOutcome} 落成新 run + findings + repair_trace</li>
 * </ul>
 *
 * <p><b>不重复实现评分与护栏</b>：本类不计算 failCount / penalty / score，
 * 全部取自 {@code outcome.baselineMetrics()} / {@code outcome.finalMetrics()} /
 * {@code outcome.trace()}。任务书明确「不要再写一套评分/护栏」。
 *
 * <p><b>新 run 不覆盖旧 run</b>：新 run 是独立一行，{@code JobStatus.runId} 指向它；
 * 源 run、源 findings、源报告完全不动。
 *
 * <p><b>失败不产出新 run</b>：任何异常只把 job 置 FAILED 并写 errorCode。
 */
@Component
public class RepairJobRunner {

    /** 阶段五 5.3：迭代上限等参数从配置读。 */
    private final ConfigService configService;

    private static final Logger log = LoggerFactory.getLogger(RepairJobRunner.class);

    static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Shanghai");

    /** 阶段进度：与校验任务保持一致的语义（DATA 5 / LOCAL 40 / NETWORK 75）。 */
    static final int PROGRESS_DATA = 5;
    static final int PROGRESS_LOCAL = 40;
    static final int PROGRESS_NETWORK = 75;

    private final ValidationJobRepository jobRepository;
    private final ValidationRunRepository runRepository;
    private final ValidationFindingRepository findingRepository;
    private final RepairTraceRepository traceRepository;
    private final ValidationOrchestrator orchestrator;
    private final ValidationOrchestrator ruleSetOrchestrator;
    private final SnapshotTripInputParser inputParser;
    private final ScoringPolicyProvider scoringPolicyProvider;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;

    public RepairJobRunner(ValidationJobRepository jobRepository,
                           ValidationRunRepository runRepository,
                           ValidationFindingRepository findingRepository,
                           RepairTraceRepository traceRepository,
                           ValidationOrchestrator orchestrator,
                           ValidationOrchestrator ruleSetOrchestrator,
                           SnapshotTripInputParser inputParser,
                           ScoringPolicyProvider scoringPolicyProvider,
                           ObjectMapper objectMapper,
                           TransactionTemplate transactionTemplate,
                         ConfigService configService) {
        this.jobRepository = jobRepository;
        this.runRepository = runRepository;
        this.findingRepository = findingRepository;
        this.traceRepository = traceRepository;
        this.orchestrator = orchestrator;
        this.ruleSetOrchestrator = ruleSetOrchestrator;
        this.inputParser = inputParser;
        this.scoringPolicyProvider = scoringPolicyProvider;
        this.objectMapper = objectMapper;
        this.transactionTemplate = transactionTemplate;
        this.configService = configService;
    }

    // ------------------------------------------------------------ 供 Service 预检

    /**
     * 422 预检：基线 fail 数是否为 0（已收敛 / 无 fail 可修正）。
     *
     * <p>用 A 的 {@code ScoringPolicy.metrics} 而不是自己数，
     * 保证与引擎内部口径完全一致（WARN 也算问题，UNKNOWN/NA 不算）。
     */
    public boolean hasRepairableFails(Long runId) {
        List<Finding> findings = loadBaselineFindings(runId);
        return scoringPolicyProvider.scoringPolicyNow().failCount(findings) > 0;
    }

    /**
     * 422 预检：是否存在<b>至少一个可执行动作</b>。
     *
     * <p>契约要求「无可执行动作 → 42201」，但「有没有动作」只有规划后才知道。
     * 这里用 A 的 {@link com.journey.domain.validation.repair.RepairPlanner}
     * <b>只做规划、不执行、不重校验</b>，成本远低于跑完整个引擎。
     *
     * <p>只要四类 MVP 动作里有任意一个返回 {@code executable=true}，就说明有救，
     * 允许提交；全部返回空或不可执行则判 42201。
     *
     * <p><b>为什么不预跑整个引擎</b>：真实联网下跑一轮要 2-3 秒，放在提交接口里
     * 会让 202 变慢到不可接受。预规划是最小代价的等价判定。
     */
    public boolean hasExecutableAction(Long runId) {
        ValidationRunEntity run = runRepository.findById(runId).orElse(null);
        if (run == null) {
            return false;
        }
        TripInput trip = inputParser.parse(run.getInputSnapshot());
        List<Finding> findings = loadBaselineFindings(runId);

        com.journey.domain.validation.data.RuleDataProvider scoped =
                ruleSetOrchestrator.buildScopedDataProvider();
        com.journey.domain.validation.repair.RepairPlanner planner =
                new com.journey.domain.validation.repair.RepairPlanner(
                        scoringPolicyProvider.engineConfig(),
                        scoped,
                        scoringPolicyProvider.replacementCandidateLibrary(),
                        new com.journey.domain.validation.repair.IncrementalRevalidator(
                                scoringPolicyProvider.engineConfig(), scoped));

        for (com.journey.domain.enums.ActionCode code
                : com.journey.domain.validation.repair.RepairPlanner.MVP_PRIORITY) {
            java.util.Optional<com.journey.domain.validation.repair.PlannedAttempt> planned =
                    planner.plan(code, trip, findings, java.util.Set.of());
            if (planned.isPresent() && planned.get().executable()) {
                log.info("Repair job precheck: {} is executable for runId={}", code, runId);
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------ 异步执行

    /**
     * 异步跑完整个修正任务链。异常一律转 FAILED，不抛回调用方。
     */
    @Async(com.journey.infra.config.AsyncConfig.VALIDATION_EXECUTOR)
    public void runAsync(Long jobId, Long tripId, Long sourceRunId) {
        try {
            execute(jobId, tripId, sourceRunId);
        } catch (com.journey.api.error.BizException ex) {
            log.warn("Repair job {} failed with business error: {}", jobId, ex.getMessage());
            markFailed(jobId, String.valueOf(ex.getErrorCode().getCode()));
        } catch (Exception ex) {
            log.error("Repair job {} failed", jobId, ex);
            markFailed(jobId, String.valueOf(
                    com.journey.api.error.ErrorCode.INTERNAL_ERROR.getCode()));
        }
    }

    private void execute(Long jobId, Long tripId, Long sourceRunId) {
        // ---------- DATA：读源 run 的输入快照 ----------
        markStage(jobId, JobStage.DATA, PROGRESS_DATA);
        ValidationRunEntity sourceRun = runRepository.findByIdAndTripId(sourceRunId, tripId)
                .orElseThrow(() -> new com.journey.api.error.BizException(
                        com.journey.api.error.ErrorCode.NOT_FOUND,
                        "源运行不存在: " + sourceRunId));
        String sourceSnapshot = sourceRun.getInputSnapshot();
        TripInput baselineTrip = inputParser.parse(sourceSnapshot);

        // ---------- LOCAL：准备基线 findings 与规则数据 ----------
        markStage(jobId, JobStage.LOCAL, PROGRESS_LOCAL);
        List<Finding> baselineFindings = loadBaselineFindings(sourceRunId);

        // ---------- NETWORK：交给 A 的引擎（内部含联网规则与增量重校验）----------
        markStage(jobId, JobStage.NETWORK, PROGRESS_NETWORK);

        // RuleDataProvider 与 RuleSetOrchestrator 同一套（本地快照 + 可选联网装饰器）
        com.journey.domain.validation.data.RuleDataProvider scoped =
                ruleSetOrchestrator.buildScopedDataProvider();

        // 阶段五 5.3：迭代上限与评分封顶均从当前配置读取（reload 后下一次修正立即生效）
        RepairEngine engine = new RepairEngine(
                scoringPolicyProvider.engineConfig(), scoped,
                scoringPolicyProvider.replacementCandidateLibrary(),
                configService.maxRepairIterations(),
                scoringPolicyProvider.scoringPolicyNow());
        RepairOutcome outcome = engine.repair(baselineTrip, baselineFindings);

        log.info("Repair job {}: engine done, status={}, stopReason={}, iterations={}, "
                        + "baseline(fail={},score={}) -> final(fail={},score={})",
                jobId, outcome.status(), outcome.stopReason(), outcome.iterations(),
                outcome.baselineMetrics().failCount(), outcome.baselineMetrics().score(),
                outcome.finalMetrics().failCount(), outcome.finalMetrics().score());

        // ---------- 落库 + 新建 run ----------
        finish(jobId, tripId, sourceSnapshot, baselineTrip, outcome);
    }

    /**
     * 写新 run + 新 findings + traces + 终态，<b>同一事务</b>内完成。
     */
    private void finish(Long jobId, Long tripId, String sourceSnapshot,
                        TripInput baselineTrip, RepairOutcome outcome) {
        transactionTemplate.executeWithoutResult(status -> {
            ValidationJobEntity job = jobRepository.findById(jobId).orElse(null);
            if (job == null || job.isFinished()) {
                return;
            }
            LocalDateTime now = LocalDateTime.now(BUSINESS_ZONE);

            // 新 run：input_snapshot 用【扁平快照结构】+ 修正后的 items
            String repairedSnapshot = buildRepairedSnapshot(sourceSnapshot, outcome.finalTrip());

            ValidationRunEntity run = new ValidationRunEntity(
                    tripId,
                    jobId,
                    orchestrator.rulesetVersion(),
                    orchestrator.configHash(),
                    repairedSnapshot,
                    now);
            run.setReportSnapshot(writeReportSnapshot(repairedSnapshot));
            run.setDatasourceVersions(writeJson(orchestrator.datasourceVersions()));
            run.setScore(outcome.finalMetrics().score());
            run.setStatus(outcome.status());
            run.setIterations(outcome.iterations());
            ValidationRunEntity savedRun = runRepository.save(run);

            // 新 findings 按新 run 落库（capped 已由引擎的 applyCaps 写回）
            List<ValidationFindingEntity> entities = new ArrayList<>(outcome.finalFindings().size());
            for (Finding finding : outcome.finalFindings()) {
                entities.add(toFindingEntity(savedRun.getId(), finding));
            }
            if (!entities.isEmpty()) {
                findingRepository.saveAll(entities);
            }

            // repair_trace 逐项落库（含 accepted=false 的回滚/建议轮）
            if (!outcome.trace().isEmpty()) {
                List<RepairTraceEntity> traces = new ArrayList<>(outcome.trace().size());
                for (RepairTrace t : outcome.trace()) {
                    traces.add(toTraceEntity(savedRun.getId(), t, now));
                }
                traceRepository.saveAll(traces);
            }

            job.markDone(now);
            jobRepository.save(job);
            log.info("Repair job {} finished, newRunId={}, iterations={}, traces={}, findings={}",
                    jobId, savedRun.getId(), outcome.iterations(), outcome.trace().size(),
                    entities.size());
        });
    }

    // ------------------------------------------------------------ 数据准备

    /** 从 validation_finding 读基线 findings 并转成领域 {@link Finding}。 */
    private List<Finding> loadBaselineFindings(Long runId) {
        List<ValidationFindingEntity> rows = findingRepository
                .findByRunIdOrderByItemDayNoAscItemOrderNoAscIdAsc(runId);
        List<Finding> result = new ArrayList<>(rows.size());
        for (ValidationFindingEntity row : rows) {
            result.add(toDomainFinding(row));
        }
        return result;
    }

    private Finding toDomainFinding(ValidationFindingEntity row) {
        ItemRef ref = null;
        if (row.getItemDayNo() != null || row.getItemOrderNo() != null) {
            ref = new ItemRef(
                    row.getItemDayNo() == null ? 0 : row.getItemDayNo(),
                    row.getItemOrderNo() == null ? 0 : row.getItemOrderNo());
        }
        return new Finding(
                ref,
                row.getRuleCode(),
                row.getRuleVersion(),
                row.getLevel(),
                readMap(row.getEvidence()),
                row.getSuggestion(),
                row.getPenalty() == null ? 0 : row.getPenalty(),
                Boolean.TRUE.equals(row.getCapped()),
                row.getDurationSource());
    }

    /**
     * 把修正后的 {@link TripInput} 映射回<b>原 input_snapshot 的扁平结构</b>。
     *
     * <p><b>为什么不直接序列化 TripInput</b>：新 run 的 input_snapshot 必须与既有 run
     * 结构一致（tripId/destination/startDate/days + item 扁平字段），否则报告快照
     * 读取、前端解析、以及与旧 run 的对比都会失效。这里以源快照为模板，
     * 只替换 days 部分，其余 trip 级字段原样保留。
     */
    @SuppressWarnings("unchecked")
    private String buildRepairedSnapshot(String sourceSnapshot, TripInput finalTrip) {
        Map<String, Object> root;
        try {
            root = objectMapper.readValue(sourceSnapshot, new TypeReference<Map<String, Object>>() {
            });
        } catch (JacksonException ex) {
            throw new com.journey.api.error.BizException(
                    com.journey.api.error.ErrorCode.INTERNAL_ERROR, "源快照解析失败");
        }

        List<Map<String, Object>> dayNodes = new ArrayList<>(finalTrip.days().size());
        for (var day : finalTrip.days()) {
            // 源快照里同 dayNo 的 day 节点作为模板，保留 date / dayStartTime 之外的自定义字段
            Map<String, Object> template = findDayNode(root, day.dayNo());

            Map<String, Object> dayNode = new LinkedHashMap<>(template);
            dayNode.put("dayNo", day.dayNo());
            if (day.date() != null) {
                dayNode.put("date", day.date().toString());
            }
            dayNode.put("dayStartTime", day.dayStartTime() == null
                    ? null : day.dayStartTime().toString());

            List<Map<String, Object>> itemNodes = new ArrayList<>(day.items().size());
            for (var item : day.items()) {
                // 【按 itemId 匹配模板，而不是 orderNo】
                //
                // 动作会交换两天槽位、删除后重编号，orderNo 与 itemId 的对应关系
                // 会变。用 orderNo 找模板会把【另一个 item 的字段】套到当前项上，
                // 导致 categoryRuleId / commuteMin / environmentSource / rulesetVersion
                // 等未改动字段丢失或串位。
                Map<String, Object> itemTemplate = findItemNodeById(root, item.itemId());
                Map<String, Object> itemNode = new LinkedHashMap<>(itemTemplate);

                // ===== 字段处理清单（评审 P2-3 要求显式化）=====
                //
                // 【A. 引擎会改动 → 以 TripInput 为准覆盖】
                //   itemId            动作执行后不变，但重编号时可能换位，必须写回
                //   orderNo           删除/交换后重编号 1..n
                //   amapPoiId         REPLACE_POI 换点
                //   poiName           随 amapPoiId 变
                //   lng / lat         随 amapPoiId 变
                //   durationMin       随新 POI 类别变
                //   durationSource    随新 POI 类别变
                //   environment       随新 POI 类别变
                //   requestedStartTime  MOVE_TO_OPEN 改时刻
                //
                // 【B. TripInput 有值才覆盖（避免 null 冲掉模板原值）】
                //   declaredCommuteMin / bufferMin / transportMode
                //   fixedBooking / mustVisit
                //
                // 【C. 保留模板原值（TripInput 里没有权威值或永远为 null）】
                //   categoryRuleId      SnapshotTripInputParser 不解析它，
                //                       item.categoryRuleKey() 恒为 null
                //   commuteMin          运行期计算值，不属输入
                //   environmentSource   来源标记，由类别解析产生
                //   rulesetVersion      项目级版本，不由动作改变
                //   itemId(trip 级)     见 A 段
                //
                // 其余 trip 级字段（tripId/destination/startDate/pace/budget/
                // tags/origin/transportMode/status）整块沿用源快照，见方法开头。

                // A 段：引擎可能改动的字段，以 TripInput 为准覆盖
                itemNode.put("itemId", item.itemId());
                itemNode.put("orderNo", item.orderNo());
                itemNode.put("amapPoiId", item.amapPoiId());
                itemNode.put("poiName", item.poiName());
                itemNode.put("lng", item.lng());
                itemNode.put("lat", item.lat());
                itemNode.put("durationMin", item.durationMin());
                itemNode.put("durationSource", item.durationSource());
                itemNode.put("environment", item.environment());
                itemNode.put("requestedStartTime", item.requestedStartTime() == null
                        ? null : item.requestedStartTime().toString());

                // 引擎不改动、且 TripInput 里没有权威值的字段：保留模板值
                //   categoryRuleId —— SnapshotTripInputParser 不解析它（快照只带 categoryRuleId，
                //   由 JpaRuleDataProvider 补 categoryRuleKey），故 item.categoryRuleKey() 恒为 null，
                //   写回去会把原始 categoryRuleId 抹成 null。这里保留模板值。
                //   commuteMin / environmentSource / rulesetVersion 等同理，模板里已有就不动。
                //
                // 下面这些 TripInput 里【有】值的字段，只有当它非 null 时才覆盖，
                // 避免把模板里的原始值冲掉：
                putIfNonNull(itemNode, "declaredCommuteMin", item.declaredCommuteMin());
                putIfNonNull(itemNode, "bufferMin", item.bufferMin());
                putIfNonNull(itemNode, "transportMode", item.transportMode());
                putIfNonNull(itemNode, "fixedBooking", item.fixedBooking());
                putIfNonNull(itemNode, "mustVisit", item.mustVisit());
                itemNodes.add(itemNode);
            }
            dayNode.put("items", itemNodes);
            dayNodes.add(dayNode);
        }
        root.put("days", dayNodes);

        return writeJsonRaw(root);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> findDayNode(Map<String, Object> root, Integer dayNo) {
        Object days = root.get("days");
        if (days instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof Map<?, ?> map && dayNo != null
                        && String.valueOf(map.get("dayNo")).equals(String.valueOf(dayNo))) {
                    return (Map<String, Object>) map;
                }
            }
        }
        return Map.of();
    }

    /**
     * 按 itemId 在整个源快照里找模板节点。
     *
     * <p>跨天查找：动作可能把项在两天之间交换，只看当前天会找不到。
     */
    @SuppressWarnings("unchecked")
    private Map<String, Object> findItemNodeById(Map<String, Object> root, Long itemId) {
        if (itemId == null) {
            return Map.of();
        }
        Object days = root.get("days");
        if (!(days instanceof List<?> dayList)) {
            return Map.of();
        }
        for (Object dayObj : dayList) {
            if (!(dayObj instanceof Map<?, ?> dayMap)) {
                continue;
            }
            Object items = dayMap.get("items");
            if (!(items instanceof List<?> itemList)) {
                continue;
            }
            for (Object itemObj : itemList) {
                if (itemObj instanceof Map<?, ?> itemMap && itemMap.get("itemId") != null
                        && String.valueOf(itemMap.get("itemId")).equals(String.valueOf(itemId))) {
                    return (Map<String, Object>) itemMap;
                }
            }
        }
        return Map.of();
    }

    /** 值非 null 才写入，避免用 null 覆盖模板里的原始值。 */
    private static void putIfNonNull(Map<String, Object> node, String key, Object value) {
        if (value != null) {
            node.put(key, value);
        }
    }

    /**
     * 用修正后的行程重新产出报告快照（含调度与通勤），与全量校验一致。
     *
     * <p>A 的交接建议「reportSnapshot 用最终行程重算」——这里复用现有编排器，
     * 保证报告与普通校验运行同构。
     *
     * <p><b>失败必须抛，不能退化成 {@code {}}</b>：契约要求 Report.reportSnapshot
     * 至少含 {@code days}；写空对象会让前端拿到一份结构残缺的报告，比任务失败更难排查。
     * 抛出去后 Runner 会把任务置 FAILED、不产出新 run，调用方能立刻看到 errorCode。
     */
    private String writeReportSnapshot(String repairedSnapshot) {
        ValidationOutcome outcome = orchestrator.validate(repairedSnapshot, StageSink.NOOP);
        java.util.Map<String, Object> snapshot = outcome.reportSnapshot();
        if (snapshot == null || snapshot.isEmpty()) {
            throw new com.journey.api.error.BizException(
                    com.journey.api.error.ErrorCode.INTERNAL_ERROR,
                    "修正后报告快照重算结果为空");
        }
        return writeJson(snapshot);
    }

    // ------------------------------------------------------------ 实体映射

    /**
     * {@link RepairTrace} → 实体。
     *
     * <p><b>target 坐标取 trace.targetItem</b>（修正前坐标），<b>不 join 当前 trip_item</b>：
     * 修正后旧项可能被替换或删除，join 会得到错误或空值。
     * {@code REOPTIMIZE_ROUTE} 是日级动作，targetItem 为 {@code {dayNo, 0}}、targetItemId 为 null。
     */
    private RepairTraceEntity toTraceEntity(Long runId, RepairTrace t, LocalDateTime createdAt) {
        Integer targetDayNo = t.targetItem() == null ? null : t.targetItem().dayNo();
        Integer targetOrderNo = t.targetItem() == null ? null : t.targetItem().orderNo();
        return new RepairTraceEntity(
                runId,
                t.iteration(),
                t.actionCode(),
                t.targetItemId(),
                targetDayNo,
                targetOrderNo,
                t.stateHash(),
                t.failCountBefore(),
                t.failCountAfter(),
                java.math.BigDecimal.valueOf(t.weightedPenaltyBefore()),
                java.math.BigDecimal.valueOf(t.weightedPenaltyAfter()),
                t.scoreBefore(),
                t.scoreAfter(),
                t.accepted(),
                truncate(t.reason(), 500),
                createdAt);
    }

    private ValidationFindingEntity toFindingEntity(Long runId, Finding f) {
        ItemRef ref = f.itemRef();
        return new ValidationFindingEntity(
                runId, null,
                ref == null ? null : ref.dayNo(),
                ref == null ? null : ref.orderNo(),
                f.ruleCode(),
                f.ruleVersion() == null ? orchestrator.rulesetVersion() : f.ruleVersion(),
                f.level(),
                writeJson(f.evidence()),
                f.suggestion(),
                f.penalty(),
                f.capped(),
                f.durationSource());
    }

    // ------------------------------------------------------------ 阶段与失败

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
        });
    }

    void markFailed(Long jobId, String errorCode) {
        transactionTemplate.executeWithoutResult(status ->
                jobRepository.findById(jobId).ifPresent(job -> {
                    if (!job.isFinished()) {
                        job.markFailed(errorCode, LocalDateTime.now(BUSINESS_ZONE));
                        jobRepository.save(job);
                        log.warn("Repair job {} marked FAILED, errorCode={}", jobId, errorCode);
                    }
                }));
    }

    // ------------------------------------------------------------ JSON 工具

    private String writeJson(Map<String, Object> value) {
        if (value == null || value.isEmpty()) {
            return "{}";
        }
        return writeJsonRaw(value);
    }

    private String writeJsonRaw(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JacksonException ex) {
            log.warn("Unable to serialize json payload");
            return "{}";
        }
    }

    private Map<String, Object> readMap(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<Map<String, Object>>() {
            });
        } catch (JacksonException ex) {
            return Map.of();
        }
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }
}