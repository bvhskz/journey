package com.journey.domain.validation;

import com.journey.domain.validation.model.Finding;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A 的 2.5 数据补测：用 B 的 2.6 场景数据实跑 {@link ValidationEngine}，
 * 逐条断言 ruleCode / level / itemRef（unknown、NA 另比 reason）与
 * {@code data/expected_from_engine.json} 一致。
 *
 * <p>与 D 的 {@code ValidationScenarioIT} 分工：本测试是领域层、无数据库、进 CI；
 * IT 覆盖真库 + HTTP 全链路。C12_REQUEST_TIME 按约定跳过。
 */
class B26ScenarioTest {

    /** 12 个可运行场景；C12_REQUEST_TIME 跳过。 */
    private static final List<String> CASES = List.of(
            "C01_BASE_PASS",
            "C02_CLOSED_MONDAY",
            "C03_LUNCH_SEGMENT",
            "C04_LAST_ENTRY",
            "C05_DAYSPAN_FAIL",
            "C06_MISSING_ORIGIN",
            "C07_DETOUR",
            "C08_BACKTRACK",
            "C09_PREFERENCE_MISS",
            "C10_BUDGET_WARN",
            "C11_BUDGET_UNKNOWN",
            "C13_NA_BRANCHES");

    private static Map<String, List<Finding>> actual;
    private static JsonNode expected;

    @BeforeAll
    static void replayAllScenarios() throws Exception {
        Path repoRoot = repoRoot();
        actual = B26Replay.runAll(repoRoot);
        JsonNode root = JsonMapper.builder()
                .build()
                .readTree(Files.readString(
                        repoRoot.resolve("data/expected_from_engine.json"), StandardCharsets.UTF_8));
        expected = root.get("expected");
        assertThat(expected).as("expected_from_engine.json 缺少 expected 节点").isNotNull();
    }

    @Test
    void matchesExpectedForAllRunnableScenarios() {
        List<String> mismatches = new ArrayList<>();
        for (String caseId : CASES) {
            List<Finding> actualFindings = actual.get(caseId);
            JsonNode expectedFindings = expected.get(caseId);
            if (actualFindings == null) {
                mismatches.add(caseId + ": 引擎未产出该场景");
                continue;
            }
            if (expectedFindings == null || !expectedFindings.isArray()) {
                mismatches.add(caseId + ": expected 缺少该场景");
                continue;
            }
            if (actualFindings.size() != expectedFindings.size()) {
                mismatches.add(caseId + ": findings 数量 expected=" + expectedFindings.size()
                        + " actual=" + actualFindings.size());
            }
            int n = Math.min(actualFindings.size(), expectedFindings.size());
            for (int i = 0; i < n; i++) {
                JsonNode exp = expectedFindings.get(i);
                Finding act = actualFindings.get(i);
                compare(caseId, i, exp, act, mismatches);
            }
        }
        assertThat(mismatches)
                .as("B-2.6 场景回放与 expected 不一致")
                .isEmpty();
    }

    private static void compare(String caseId, int index, JsonNode exp, Finding act, List<String> mismatches) {
        String expRule = exp.path("ruleCode").asString("");
        String expLevel = exp.path("level").asString("");
        String expRef = refOf(exp.get("itemRef"));
        String expReason = exp.path("reason").asString("");

        String actRule = act.ruleCode().getCode();
        String actLevel = act.level().name();
        String actRef = refOf(act);
        String actReason = reasonOf(act);

        if (!expRule.equals(actRule) || !expLevel.equals(actLevel) || !expRef.equals(actRef)) {
            mismatches.add(String.format("%s[%d]: expected %s/%s/%s actual %s/%s/%s",
                    caseId, index, expRule, expLevel, expRef, actRule, actLevel, actRef));
            return;
        }
        // reason 只有在 expected 给出的是纯原因码时才比较（PASS/WARN 的 reason 可能含 "daySpan=..." 等证据串）
        if (!expReason.isEmpty() && !expReason.contains("=") && !expReason.equals(actReason)) {
            mismatches.add(String.format("%s[%d] %s/%s/%s: reason expected=%s actual=%s",
                    caseId, index, expRule, expLevel, expRef, expReason, actReason));
        }
    }

    private static String refOf(JsonNode ref) {
        if (ref == null || ref.isNull()) {
            return "trip";
        }
        return "d" + ref.path("dayNo").asInt() + "#" + ref.path("orderNo").asInt();
    }

    private static String refOf(Finding finding) {
        if (finding.itemRef() == null) {
            return "trip";
        }
        return "d" + finding.itemRef().dayNo() + "#" + finding.itemRef().orderNo();
    }

    private static String reasonOf(Finding finding) {
        if (finding.evidence() == null) {
            return "";
        }
        Object reason = finding.evidence().get("reason");
        return reason == null ? "" : String.valueOf(reason);
    }

    /** Maven 在 backend/ 下运行；IDE 可能在仓库根目录。 */
    private static Path repoRoot() {
        Path cwd = Path.of("").toAbsolutePath();
        if (Files.isDirectory(cwd.resolve("data"))) {
            return cwd;
        }
        Path parent = cwd.getParent();
        if (parent != null && Files.isDirectory(parent.resolve("data"))) {
            return parent;
        }
        throw new IllegalStateException("找不到仓库 data 目录，cwd=" + cwd);
    }
}
