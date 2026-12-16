package com.journey.domain.validation.repair;

import com.journey.domain.enums.ActionCode;
import com.journey.domain.enums.RunStatus;
import com.journey.domain.validation.data.RuleDataProvider;
import com.journey.domain.validation.engine.EngineConfig;
import com.journey.domain.validation.model.Finding;
import com.journey.domain.validation.model.TripInput;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * 修正引擎：驱动 M5 迭代闭环（规划 → 增量重校验 → 字典序接受/回滚 → 护栏）。
 *
 * <p>每轮按固定优先级 REPLACE_POI → MOVE_TO_OPEN → REOPTIMIZE_ROUTE → DELETE_ITEM
 * 各尝试至多一次；前一轮被拒绝的动作签名在后续轮次跳过，避免重复尝试。
 * 停止条件：failCount=0（CONVERGED）、stateHash 重复（REPEATED_STATE）、
 * 超过迭代上限（MAX_ITERATIONS）或已无可执行动作（NO_ACTION，NOT_CONVERGED）。
 */
public final class RepairEngine {

    public static final int DEFAULT_MAX_ITERATIONS = 3;

    private final RepairActionPlanner planner;
    private final ScoringPolicy scoring;
    private final ConvergenceGuard guard = new ConvergenceGuard();
    private final int maxIterations;

    public RepairEngine(EngineConfig config, RuleDataProvider data, RepairCandidateSource candidates) {
        this(config, data, candidates, DEFAULT_MAX_ITERATIONS, new ScoringPolicy());
    }

    public RepairEngine(EngineConfig config, RuleDataProvider data, RepairCandidateSource candidates,
                        int maxIterations) {
        this(config, data, candidates, maxIterations, new ScoringPolicy());
    }

    /**
     * 阶段五 5.3：评分封顶由配置注入（默认 2/1）。
     *
     * <p>{@code RepairJobRunner} 每次任务从 {@code ScoringPolicyProvider.scoringPolicyNow()}
     * 取当前配置封顶，保证 reload 后普通校验与修正链路使用同一口径。
     */
    public RepairEngine(EngineConfig config, RuleDataProvider data, RepairCandidateSource candidates,
                        int maxIterations, ScoringPolicy scoringPolicy) {
        this(createPlanner(config, data, candidates), maxIterations, scoringPolicy);
    }

    RepairEngine(RepairActionPlanner planner, int maxIterations) {
        this(planner, maxIterations, new ScoringPolicy());
    }

    RepairEngine(RepairActionPlanner planner, int maxIterations, ScoringPolicy scoringPolicy) {
        this.planner = Objects.requireNonNull(planner, "planner");
        this.maxIterations = Math.max(1, maxIterations);
        this.scoring = scoringPolicy == null ? new ScoringPolicy() : scoringPolicy;
    }

    private static RepairPlanner createPlanner(EngineConfig config, RuleDataProvider data,
                                               RepairCandidateSource candidates) {
        EngineConfig effectiveConfig = config == null ? EngineConfig.defaults() : config;
        Objects.requireNonNull(data, "data");
        return new RepairPlanner(effectiveConfig, data, candidates,
                new IncrementalRevalidator(effectiveConfig, data));
    }

    /**
     * 从基线行程与基线 findings 出发执行修正迭代。
     */
    public RepairOutcome repair(TripInput baselineTrip, List<Finding> baselineFindings) {
        Objects.requireNonNull(baselineTrip, "baselineTrip");
        List<Finding> baseline = baselineFindings == null ? List.of() : List.copyOf(baselineFindings);
        RepairMetrics baselineMetrics = scoring.metrics(baseline);
        if (baselineMetrics.failCount() == 0) {
            return new RepairOutcome(
                    baselineTrip,
                    scoring.applyCaps(baseline),
                    List.of(),
                    RunStatus.CONVERGED,
                    "failCount=0",
                    0,
                    baselineMetrics,
                    baselineMetrics);
        }

        TripInput currentTrip = baselineTrip;
        List<Finding> currentFindings = baseline;
        RepairMetrics currentMetrics = baselineMetrics;
        String currentHash = ConvergenceGuard.stateHash(currentTrip);
        Set<String> seenHashes = new HashSet<>();
        seenHashes.add(currentHash);
        Set<String> rejectedSignatures = new HashSet<>();
        List<RepairTrace> trace = new ArrayList<>();
        RunStatus status = null;
        String stopReason = null;
        int iterations = 0;

        for (int round = 1; round <= maxIterations && status == null; round++) {
            boolean attemptedExecutable = false;
            boolean acceptedAny = false;
            boolean traceAdded = false;

            for (ActionCode actionCode : RepairPlanner.MVP_PRIORITY) {
                Optional<PlannedAttempt> planned = planner.plan(
                        actionCode, currentTrip, currentFindings, rejectedSignatures);
                if (planned.isEmpty()) {
                    continue;
                }
                PlannedAttempt attempt = planned.get();
                if (!attempt.executable()) {
                    trace.add(new RepairTrace(
                            round, actionCode, attempt.targetItem(), attempt.targetItemId(),
                            currentMetrics.failCount(), currentMetrics.failCount(),
                            currentMetrics.weightedPenalty(), currentMetrics.weightedPenalty(),
                            currentMetrics.score(), currentMetrics.score(),
                            false, attempt.reason(), currentHash));
                    rejectedSignatures.add(attempt.signature());
                    traceAdded = true;
                    continue;
                }

                attemptedExecutable = true;
                RepairMetrics afterMetrics = scoring.metrics(attempt.newFindings());
                String nextHash = ConvergenceGuard.stateHash(attempt.newTrip());
                RepairTrace row = new RepairTrace(
                        round, actionCode, attempt.targetItem(), attempt.targetItemId(),
                        currentMetrics.failCount(), afterMetrics.failCount(),
                        currentMetrics.weightedPenalty(), afterMetrics.weightedPenalty(),
                        currentMetrics.score(), afterMetrics.score(),
                        false, attempt.reason(), nextHash);
                traceAdded = true;

                if (guard.isRepeated(seenHashes, nextHash)) {
                    trace.add(new RepairTrace(
                            row.iteration(), row.actionCode(), row.targetItem(), row.targetItemId(),
                            row.failCountBefore(), row.failCountAfter(),
                            row.weightedPenaltyBefore(), row.weightedPenaltyAfter(),
                            row.scoreBefore(), row.scoreAfter(),
                            false, "重复 stateHash，回滚并停止", nextHash));
                    status = RunStatus.NOT_CONVERGED;
                    stopReason = "REPEATED_STATE";
                    break;
                }
                if (guard.accept(currentMetrics, afterMetrics)) {
                    trace.add(new RepairTrace(
                            row.iteration(), row.actionCode(), row.targetItem(), row.targetItemId(),
                            row.failCountBefore(), row.failCountAfter(),
                            row.weightedPenaltyBefore(), row.weightedPenaltyAfter(),
                            row.scoreBefore(), row.scoreAfter(),
                            true, attempt.reason(), nextHash));
                    currentTrip = attempt.newTrip();
                    currentFindings = attempt.newFindings();
                    currentMetrics = afterMetrics;
                    currentHash = nextHash;
                    seenHashes.add(nextHash);
                    acceptedAny = true;
                    if (currentMetrics.failCount() == 0) {
                        status = RunStatus.CONVERGED;
                        stopReason = "failCount=0";
                        break;
                    }
                } else {
                    trace.add(new RepairTrace(
                            row.iteration(), row.actionCode(), row.targetItem(), row.targetItemId(),
                            row.failCountBefore(), row.failCountAfter(),
                            row.weightedPenaltyBefore(), row.weightedPenaltyAfter(),
                            row.scoreBefore(), row.scoreAfter(),
                            false, "字典序未严格改善，回滚", nextHash));
                    rejectedSignatures.add(attempt.signature());
                }
            }

            if (traceAdded) {
                iterations = round;
            }
            if (status != null) {
                break;
            }
            if (!attemptedExecutable && !acceptedAny) {
                status = RunStatus.NOT_CONVERGED;
                stopReason = "NO_ACTION";
                break;
            }
        }

        if (status == null) {
            if (currentMetrics.failCount() == 0) {
                status = RunStatus.CONVERGED;
                stopReason = "failCount=0";
            } else {
                status = RunStatus.NOT_CONVERGED;
                stopReason = "MAX_ITERATIONS";
            }
        }

        List<Finding> finalFindings = scoring.applyCaps(currentFindings);
        RepairMetrics finalMetrics = scoring.metrics(currentFindings);
        return new RepairOutcome(
                currentTrip,
                finalFindings,
                trace,
                status,
                stopReason,
                iterations,
                baselineMetrics,
                finalMetrics);
    }
}
