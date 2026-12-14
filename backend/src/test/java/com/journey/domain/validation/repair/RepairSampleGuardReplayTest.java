package com.journey.domain.validation.repair;

import com.journey.domain.enums.FindingLevel;
import com.journey.domain.enums.RuleCode;
import com.journey.domain.validation.model.DayPlan;
import com.journey.domain.validation.model.Finding;
import com.journey.domain.validation.model.ItemRef;
import com.journey.domain.validation.model.PlanItem;
import com.journey.domain.validation.model.TripInput;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * B-4.6 六条修正轨迹样本对拍：使用 A 的 {@link ScoringPolicy} 与
 * {@link ConvergenceGuard}（stateHash / 字典序接受 / 重复状态检测）重放
 * {@code data/repair_samples.json}，逐项断言 expected 的 status、iterations、
 * baseline/finalScore 与逐轮 11 字段轨迹。
 */
class RepairSampleGuardReplayTest {

    private static JsonNode samples;

    private final ScoringPolicy scoring = new ScoringPolicy();
    private final ConvergenceGuard guard = new ConvergenceGuard();

    @BeforeAll
    static void loadSamples() throws IOException {
        try (InputStream in = RepairSampleGuardReplayTest.class.getClassLoader()
                .getResourceAsStream("demo/repair_samples.json")) {
            assertThat(in).as("classpath demo/repair_samples.json").isNotNull();
            samples = JsonMapper.builder().build().readTree(in.readAllBytes());
        }
    }

    @Test
    void replaysAllSixSamplesThroughAGuardAndScoring() {
        Set<String> autoActions = new HashSet<>();
        for (JsonNode node : samples.path("_meta").path("autoExecutableActions")) {
            autoActions.add(node.asString());
        }
        int count = 0;
        List<String> ids = new ArrayList<>();
        for (JsonNode sample : samples.path("samples")) {
            String id = text(sample, "caseId");
            ids.add(id);
            count++;
            JsonNode expected = sample.path("expected");
            ReplayOutcome got = replay(sample, autoActions);

            assertThat(got.status()).as("%s status", id).isEqualTo(text(expected, "status"));
            if (expected.hasNonNull("reason")) {
                assertThat(got.reason()).as("%s reason", id).isEqualTo(text(expected, "reason"));
            }
            if (expected.has("iterations")) {
                assertThat(got.iterations()).as("%s iterations", id)
                        .isEqualTo(expected.path("iterations").asInt());
            }
            if (expected.has("finalScore")) {
                assertThat(got.finalMetrics().score()).as("%s finalScore", id)
                        .isEqualTo(expected.path("finalScore").asInt());
            }
            JsonNode expBase = expected.path("baseline");
            assertThat(got.baselineMetrics()).as("%s baseline", id)
                    .isEqualTo(new RepairMetrics(
                            expBase.path("failCount").asInt(),
                            expBase.path("weightedPenalty").asInt(),
                            expBase.path("cappedPenalty").asInt(),
                            expBase.path("score").asInt()));
            List<TraceRow> expTrace = new ArrayList<>();
            for (JsonNode row : expected.path("trace")) {
                expTrace.add(toTraceRow(row));
            }
            assertThat(got.trace()).as("%s trace", id).isEqualTo(expTrace);
        }
        assertThat(count).isEqualTo(6);
        assertThat(ids).contains("REPAIR-01", "REPAIR-02", "REPAIR-03", "R42-01", "OSC-01", "OSC-02");
    }

    @Test
    void oscillationAndIterationCapReasonsComeFromGuard() {
        Set<String> autoActions = new HashSet<>();
        for (JsonNode node : samples.path("_meta").path("autoExecutableActions")) {
            autoActions.add(node.asString());
        }
        for (JsonNode sample : samples.path("samples")) {
            String id = text(sample, "caseId");
            if ("OSC-01".equals(id)) {
                ReplayOutcome got = replay(sample, autoActions);
                assertThat(got.status()).isEqualTo("NOT_CONVERGED");
                assertThat(got.reason()).isEqualTo("REPEATED_STATE");
                assertThat(got.trace().get(got.trace().size() - 1).reason())
                        .isEqualTo("重复 stateHash，回滚并停止");
            } else if ("OSC-02".equals(id)) {
                ReplayOutcome got = replay(sample, autoActions);
                assertThat(got.status()).isEqualTo("NOT_CONVERGED");
                assertThat(got.reason()).isEqualTo("MAX_ITERATIONS");
                assertThat(got.iterations()).isEqualTo(3);
            }
        }
    }

    // ------------------------------------------------------------ replay

    private ReplayOutcome replay(JsonNode sample, Set<String> autoActions) {
        JsonNode baseline = sample.path("baseline");
        List<Finding> currentFindings = toFindings(baseline.path("findings"));
        RepairMetrics baselineMetrics = scoring.metrics(currentFindings);
        RepairMetrics current = baselineMetrics;

        Set<String> seenHashes = new HashSet<>();
        seenHashes.add(ConvergenceGuard.stateHash(toTrip(baseline.path("items"))));
        String status = null;
        String reason = null;
        int iterations = 0;
        List<TraceRow> trace = new ArrayList<>();

        for (JsonNode step : sample.path("iterations")) {
            iterations = step.path("iteration").asInt(iterations);
            String actionCode = text(step, "actionCode");
            ItemRef target = toItemRef(step.get("targetItem"));
            RepairMetrics next = scoring.metrics(toFindings(step.path("findingsAfter")));

            if (!autoActions.contains(actionCode)) {
                trace.add(row(iterations, actionCode, target, current, next, false,
                        "非 MVP 动作仅生成建议，不进入自动迭代"));
                continue;
            }
            String nextHash = ConvergenceGuard.stateHash(toTrip(step.path("itemsAfter")));
            if (guard.isRepeated(seenHashes, nextHash)) {
                trace.add(row(iterations, actionCode, target, current, next, false,
                        "重复 stateHash，回滚并停止"));
                status = "NOT_CONVERGED";
                reason = "REPEATED_STATE";
                break;
            }
            if (!guard.accept(current, next)) {
                trace.add(row(iterations, actionCode, target, current, next, false,
                        "字典序未严格改善，回滚"));
                continue;
            }
            trace.add(row(iterations, actionCode, target, current, next, true, actionCode));
            current = next;
            seenHashes.add(nextHash);
            if (current.failCount() == 0) {
                status = "CONVERGED";
                reason = "failCount=0";
                break;
            }
        }
        if (status == null) {
            if (current.failCount() == 0) {
                status = "CONVERGED";
                reason = "failCount=0";
            } else {
                status = "NOT_CONVERGED";
                reason = "MAX_ITERATIONS";
            }
        }
        return new ReplayOutcome(status, reason, iterations, baselineMetrics, current, trace);
    }

    private static TraceRow row(int iteration, String actionCode, ItemRef target,
                                RepairMetrics before, RepairMetrics after,
                                boolean accepted, String reason) {
        return new TraceRow(
                iteration,
                actionCode,
                target,
                before.failCount(),
                after.failCount(),
                before.weightedPenalty(),
                after.weightedPenalty(),
                before.score(),
                after.score(),
                accepted,
                reason);
    }

    private static TraceRow toTraceRow(JsonNode node) {
        return new TraceRow(
                node.path("iteration").asInt(),
                text(node, "actionCode"),
                toItemRef(node.get("targetItem")),
                node.path("failCountBefore").asInt(),
                node.path("failCountAfter").asInt(),
                node.path("weightedPenaltyBefore").asInt(),
                node.path("weightedPenaltyAfter").asInt(),
                node.path("scoreBefore").asInt(),
                node.path("scoreAfter").asInt(),
                node.path("accepted").asBoolean(),
                text(node, "reason"));
    }

    private static TripInput toTrip(JsonNode items) {
        Map<Integer, List<PlanItem>> byDay = new TreeMap<>();
        if (items != null && items.isArray()) {
            for (JsonNode node : items) {
                int dayNo = node.path("dayNo").asInt(1);
                byDay.computeIfAbsent(dayNo, key -> new ArrayList<>()).add(toPlanItem(node));
            }
        }
        List<DayPlan> days = new ArrayList<>();
        for (Map.Entry<Integer, List<PlanItem>> entry : byDay.entrySet()) {
            List<PlanItem> list = new ArrayList<>(entry.getValue());
            list.sort(Comparator.comparingInt(item ->
                    item.orderNo() == null ? Integer.MAX_VALUE : item.orderNo()));
            days.add(new DayPlan(entry.getKey(), null, null, list));
        }
        return new TripInput(1L, "广州", "STANDARD", 100, 300,
                List.of(), null, "TRANSIT", days);
    }

    private static PlanItem toPlanItem(JsonNode node) {
        String requested = text(node, "requestedStartTime");
        LocalTime requestedTime = requested == null ? null : LocalTime.parse(requested);
        Integer orderNo = node.has("orderNo") ? node.path("orderNo").asInt() : null;
        return new PlanItem(
                null,
                orderNo,
                text(node, "amapPoiId"),
                text(node, "poiName"),
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                requestedTime,
                null,
                null,
                text(node, "transportMode"),
                node.path("fixedBooking").asBoolean(false),
                node.path("mustVisit").asBoolean(false),
                List.of());
    }

    private static List<Finding> toFindings(JsonNode findings) {
        List<Finding> result = new ArrayList<>();
        if (findings != null && findings.isArray()) {
            for (JsonNode node : findings) {
                int penalty = node.has("penalty") && !node.get("penalty").isNull()
                        ? node.path("penalty").asInt() : 0;
                result.add(new Finding(
                        toItemRef(node.get("itemRef")),
                        RuleCode.fromCode(text(node, "ruleCode")),
                        text(node, "ruleVersion"),
                        FindingLevel.valueOf(text(node, "level")),
                        Map.of(),
                        text(node, "suggestion"),
                        penalty,
                        false,
                        text(node, "durationSource")));
            }
        }
        return result;
    }

    private static ItemRef toItemRef(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return null;
        }
        return new ItemRef(node.path("dayNo").asInt(), node.path("orderNo").asInt());
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        return value.asString(null);
    }

    private record TraceRow(
            int iteration,
            String actionCode,
            ItemRef targetItem,
            int failCountBefore,
            int failCountAfter,
            int weightedPenaltyBefore,
            int weightedPenaltyAfter,
            int scoreBefore,
            int scoreAfter,
            boolean accepted,
            String reason
    ) {
    }

    private record ReplayOutcome(
            String status,
            String reason,
            int iterations,
            RepairMetrics baselineMetrics,
            RepairMetrics finalMetrics,
            List<TraceRow> trace
    ) {
    }
}
