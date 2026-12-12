package com.journey.domain.validation;

import com.journey.application.AliasMapping;
import com.journey.domain.enums.UnknownReason;
import com.journey.domain.map.PoiCandidate;
import com.journey.domain.validation.data.CategoryRule;
import com.journey.domain.validation.data.CommuteOutcome;
import com.journey.domain.validation.data.OpenPeriodInfo;
import com.journey.domain.validation.data.PoiKnowledge;
import com.journey.domain.validation.data.PoiLookup;
import com.journey.domain.validation.data.RuleDataProvider;
import com.journey.domain.validation.engine.EngineConfig;
import com.journey.domain.validation.engine.ValidationEngine;
import com.journey.domain.validation.engine.ValidationResult;
import com.journey.domain.validation.model.DayPlan;
import com.journey.domain.validation.model.Finding;
import com.journey.domain.validation.model.Origin;
import com.journey.domain.validation.model.PlanItem;
import com.journey.domain.validation.model.TripInput;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 阶段三 3.5 验收：回放 B 的 36 条联网规则标注样本（data/labeled_samples.json）。
 *
 * <p>标注覆盖 R1.1 / R1.2 / R2.1 / R2.2 的 PASS / WARN / FAIL / UNKNOWN / N/A；
 * 本测试用带网络能力的 provider 构造检索候选、通勤与失败原因，跑真实
 * {@link ValidationEngine}，逐条断言 level、itemRef 与关键 evidence。
 */
class Phase3LabeledSampleTest {

    @Test
    void replaysAllLabeledSamples() throws Exception {
        Path repoRoot = repoRoot();
        JsonNode root = JsonMapper.builder().build().readTree(
                Files.readString(repoRoot.resolve("data/labeled_samples.json"),
                        StandardCharsets.UTF_8));
        JsonNode cases = root.get("cases");
        assertThat(cases).as("labeled_samples.json 缺少 cases").isNotNull();

        List<String> mismatches = new ArrayList<>();
        AliasMapping aliases = AliasMapping.load(JsonMapper.builder().build());
        for (JsonNode caseNode : cases) {
            replay(caseNode, aliases, mismatches);
        }
        assertThat(mismatches)
                .as("3.5 标注样本回放不一致")
                .isEmpty();
    }

    private void replay(JsonNode caseNode, AliasMapping aliases, List<String> mismatches) {
        String caseId = caseNode.path("caseId").asString("");
        TripInput trip = tripOf(caseNode);
        RuleDataProvider provider = providerOf(caseNode, aliases);
        ValidationResult result = new ValidationEngine(EngineConfig.defaults())
                .validate(trip, provider);

        for (JsonNode expected : caseNode.path("expected")) {
            String ruleCode = expected.path("ruleCode").asString("");
            JsonNode ref = expected.get("itemRef");
            Finding actual = find(result.findings(), ruleCode, ref);
            if (actual == null) {
                mismatches.add(caseId + ": 缺少 finding " + ruleCode + " " + refText(ref));
                continue;
            }
            String expectedLevel = expected.path("level").asString("");
            if (!expectedLevel.equals(actual.level().name())) {
                mismatches.add(String.format("%s %s %s: level expected=%s actual=%s",
                        caseId, ruleCode, refText(ref), expectedLevel, actual.level()));
                continue;
            }
            compareEvidence(caseId, ruleCode, refText(ref), expected.get("evidence"),
                    actual.evidence(), mismatches);
        }
    }

    // ------------------------------------------------------------ 期望模型 → provider

    private static RuleDataProvider providerOf(JsonNode caseNode, AliasMapping aliases) {
        Expected expected = Expected.of(caseNode);
        PoiLookup lookup = expected.lookupOf(caseNode);
        int firstLeg = expected.firstLeg();
        int secondLeg = expected.secondLeg();
        boolean failSecondLeg = expected.failSecondLeg();

        return new RuleDataProvider() {
            @Override
            public List<CategoryRule> categoryRules() {
                return List.of(new CategoryRule(1L, "test", "test", 60, "INDOOR", 100, 90));
            }

            @Override
            public PoiKnowledge knowledgeOf(PlanItem item) {
                return null;
            }

            @Override
            public OpenPeriodInfo openPeriodOf(PlanItem item, LocalDate date) {
                return null;
            }

            @Override
            public Integer commuteMinutes(TripInput trip, DayPlan day,
                                          PlanItem previous, PlanItem current) {
                return previous == null ? firstLeg : secondLeg;
            }

            @Override
            public CommuteOutcome commuteOutcome(TripInput trip, DayPlan day,
                                                 PlanItem previous, PlanItem current) {
                if (failSecondLeg && previous != null) {
                    return CommuteOutcome.failed(UnknownReason.AMAP_TIMEOUT);
                }
                return CommuteOutcome.ok(previous == null ? firstLeg : secondLeg);
            }

            @Override
            public PoiLookup poiLookupOf(TripInput trip, PlanItem item) {
                return lookup;
            }

            @Override
            public Set<String> aliasesOf(String amapPoiId) {
                return aliases.aliasesOf(amapPoiId);
            }

            @Override
            public String canonicalNameOf(String amapPoiId) {
                return aliases.canonicalNameOf(amapPoiId);
            }

            @Override
            public boolean supportsNetworkRules() {
                return true;
            }
        };
    }

    // ------------------------------------------------------------ 样本 → TripInput

    private static TripInput tripOf(JsonNode caseNode) {
        JsonNode trip = caseNode.get("trip");
        List<String> tags = new ArrayList<>();
        if (trip.get("tags") != null && trip.get("tags").isArray()) {
            trip.get("tags").forEach(tag -> tags.add(tag.asString()));
        }
        JsonNode originNode = trip.get("origin");
        Origin origin = originNode == null || originNode.isNull() ? null : new Origin(
                text(originNode, "name"),
                number(originNode, "lng"),
                number(originNode, "lat"));

        int dayCount = trip.path("days").asInt(1);
        List<JsonNode> itemNodes = new ArrayList<>();
        if (caseNode.get("items") != null && caseNode.get("items").isArray()) {
            caseNode.get("items").forEach(itemNodes::add);
        }

        List<DayPlan> days = new ArrayList<>();
        for (int dayNo = 1; dayNo <= dayCount; dayNo++) {
            LocalTime dayStart = dayStartOf(trip, dayNo);
            List<PlanItem> items = new ArrayList<>();
            for (JsonNode node : itemNodes) {
                if (node.path("dayNo").asInt(0) != dayNo) {
                    continue;
                }
                items.add(planItemOf(node, trip));
            }
            items.sort((a, b) -> Integer.compare(a.orderNo(), b.orderNo()));
            days.add(new DayPlan(dayNo, LocalDate.parse(trip.path("startDate").asString())
                    .plusDays(dayNo - 1L), dayStart, items));
        }

        return new TripInput(
                1L,
                text(trip, "destinationCity"),
                text(trip, "pace"),
                integer(trip, "budgetMin"),
                integer(trip, "budgetMax"),
                tags,
                origin,
                text(trip, "transportMode"),
                days);
    }

    private static PlanItem planItemOf(JsonNode node, JsonNode trip) {
        String transportMode = text(node, "transportMode");
        if (transportMode == null) {
            transportMode = text(trip, "transportMode");
        }
        return new PlanItem(
                (long) node.path("orderNo").asInt(0),
                node.path("orderNo").asInt(0),
                text(node, "amapPoiId"),
                text(node, "poiName"),
                number(node, "lng"),
                number(node, "lat"),
                "test",
                null,
                null,
                null,
                "test",
                "UNKNOWN",
                time(node, "requestedStartTime"),
                integer(node, "declaredCommuteMin"),
                10,
                transportMode,
                bool(node, "fixedBooking"),
                bool(node, "mustVisit"),
                List.of());
    }

    private static LocalTime dayStartOf(JsonNode trip, int dayNo) {
        JsonNode settings = trip.get("daySettings");
        if (settings != null && settings.isArray()) {
            for (JsonNode setting : settings) {
                if (setting.path("dayNo").asInt(0) == dayNo) {
                    LocalTime parsed = time(setting, "dayStartTime");
                    return parsed == null ? LocalTime.of(9, 0) : parsed;
                }
            }
        }
        return LocalTime.of(9, 0);
    }

    // ------------------------------------------------------------ finding 匹配与证据比较

    private static Finding find(List<Finding> findings, String ruleCode, JsonNode ref) {
        for (Finding finding : findings) {
            if (!finding.ruleCode().getCode().equals(ruleCode)) {
                continue;
            }
            if (ref == null || ref.isNull()) {
                if (finding.itemRef() == null) {
                    return finding;
                }
                continue;
            }
            if (finding.itemRef() != null
                    && finding.itemRef().dayNo() != null
                    && finding.itemRef().dayNo() == ref.path("dayNo").asInt(0)
                    && finding.itemRef().orderNo() != null
                    && finding.itemRef().orderNo() == ref.path("orderNo").asInt(0)) {
                return finding;
            }
        }
        return null;
    }

    private static void compareEvidence(String caseId, String ruleCode, String ref,
                                        JsonNode expected, java.util.Map<String, Object> actual,
                                        List<String> mismatches) {
        if (expected == null || expected.isNull() || actual == null) {
            return;
        }
        for (String key : new String[]{
                "inputName", "candidateName", "candidateCity", "tripCity", "actualMode",
                "actualLeg", "unknownReason", "reason", "matchSource", "canonicalName"}) {
            if (expected.has(key)) {
                String exp = text(expected, key);
                Object act = actual.get(key);
                String actText = act == null ? null : String.valueOf(act);
                if (!java.util.Objects.equals(exp, actText)) {
                    mismatches.add(String.format("%s %s %s: evidence.%s expected=%s actual=%s",
                            caseId, ruleCode, ref, key, exp, actText));
                }
            }
        }
        for (String key : new String[]{"similarity", "threshold", "declaredCommuteMin",
                "actualCommuteMin", "deltaMin", "thresholdMin", "attempts"}) {
            if (expected.has(key)) {
                JsonNode expectedNode = expected.get(key);
                if (expectedNode == null || expectedNode.isNull()) {
                    if (!actual.containsKey(key) || actual.get(key) != null) {
                        mismatches.add(String.format("%s %s %s: evidence.%s expected=null actual=%s",
                                caseId, ruleCode, ref, key, actual.get(key)));
                    }
                    continue;
                }
                double exp = expectedNode.asDouble();
                Object act = actual.get(key);
                if (!(act instanceof Number number) || Math.abs(number.doubleValue() - exp) > 0.001) {
                    mismatches.add(String.format("%s %s %s: evidence.%s expected=%s actual=%s",
                            caseId, ruleCode, ref, key, exp, act));
                }
            }
        }
        if (expected.has("requestedStartTime")) {
            compareNullableText(caseId, ruleCode, ref, "requestedStartTime",
                    text(expected, "requestedStartTime"), actual, mismatches);
        }
        if (expected.has("earliestStartTime")) {
            compareNullableText(caseId, ruleCode, ref, "earliestStartTime",
                    text(expected, "earliestStartTime"), actual, mismatches);
        }
        if (expected.has("aliasMatch")) {
            boolean expectedValue = expected.path("aliasMatch").asBoolean(false);
            Object actualValue = actual.get("aliasMatch");
            if (!(actualValue instanceof Boolean bool) || bool != expectedValue) {
                mismatches.add(String.format("%s %s %s: evidence.aliasMatch expected=%s actual=%s",
                        caseId, ruleCode, ref, expectedValue, actualValue));
            }
        }
    }

    private static void compareNullableText(String caseId, String ruleCode, String ref, String key,
                                            String expected, java.util.Map<String, Object> actual,
                                            List<String> mismatches) {
        Object value = actual.get(key);
        String actualText = value == null ? null : String.valueOf(value);
        if (!java.util.Objects.equals(expected, actualText)) {
            mismatches.add(String.format("%s %s %s: evidence.%s expected=%s actual=%s",
                    caseId, ruleCode, ref, key, expected, actualText));
        }
    }

    private static String refText(JsonNode ref) {
        return ref == null || ref.isNull()
                ? "trip"
                : "d" + ref.path("dayNo").asInt() + "#" + ref.path("orderNo").asInt();
    }

    // ------------------------------------------------------------ 期望解析

    private record Expected(JsonNode r11, JsonNode r12, JsonNode r21, JsonNode r22) {

        static Expected of(JsonNode caseNode) {
            JsonNode r11 = null;
            JsonNode r12 = null;
            JsonNode r21 = null;
            JsonNode r22 = null;
            for (JsonNode expected : caseNode.path("expected")) {
                switch (expected.path("ruleCode").asString("")) {
                    case "R1.1" -> r11 = expected;
                    case "R1.2" -> r12 = expected;
                    case "R2.1" -> r21 = expected;
                    case "R2.2" -> r22 = expected;
                    default -> {
                    }
                }
            }
            return new Expected(r11, r12, r21, r22);
        }

        PoiLookup lookupOf(JsonNode caseNode) {
            JsonNode rule = r11 != null ? r11 : r12;
            if (rule == null) {
                return PoiLookup.unsupported();
            }
            JsonNode evidence = rule.get("evidence");
            String unknownReason = text(evidence, "unknownReason");
            if (unknownReason != null) {
                return PoiLookup.failed(UnknownReason.valueOf(unknownReason));
            }
            JsonNode firstItem = caseNode.path("items").path(0);
            String candidateName = text(evidence, "candidateName");
            if (candidateName == null) {
                candidateName = text(firstItem, "poiName");
            }
            String candidateCity = text(evidence, "candidateCity");
            if (candidateCity == null) {
                candidateCity = text(firstItem, "cityName");
            }
            PoiCandidate candidate = new PoiCandidate(
                    text(firstItem, "amapPoiId"),
                    candidateName,
                    null,
                    candidateCity,
                    null,
                    number(firstItem, "lng"),
                    number(firstItem, "lat"),
                    null,
                    null,
                    null);
            return PoiLookup.found(List.of(candidate));
        }

        int firstLeg() {
            if (r22 != null) {
                Integer value = integer(r22.get("evidence"), "item1OriginCommuteMin");
                if (value != null) {
                    return value;
                }
            }
            return 10;
        }

        int secondLeg() {
            if (r21 != null) {
                Integer value = integer(r21.get("evidence"), "actualCommuteMin");
                if (value != null) {
                    return value;
                }
            }
            if (r22 != null) {
                Integer value = integer(r22.get("evidence"), "item2CommuteMin");
                if (value != null) {
                    return value;
                }
            }
            return 10;
        }

        boolean failSecondLeg() {
            return isUnknown(r21) || isUnknown(r22);
        }

        private static boolean isUnknown(JsonNode expected) {
            return expected != null
                    && "UNKNOWN".equals(expected.path("level").asString(""));
        }
    }

    // ------------------------------------------------------------ JSON 工具

    private static String text(JsonNode node, String field) {
        if (node == null || node.isNull()) {
            return null;
        }
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asString(null);
    }

    private static Integer integer(JsonNode node, String field) {
        if (node == null || node.isNull()) {
            return null;
        }
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asInt();
    }

    private static Double number(JsonNode node, String field) {
        if (node == null || node.isNull()) {
            return null;
        }
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asDouble();
    }

    private static LocalTime time(JsonNode node, String field) {
        String value = text(node, field);
        return value == null || value.isBlank() ? null : LocalTime.parse(value);
    }

    private static boolean bool(JsonNode node, String field) {
        JsonNode value = node == null || node.isNull() ? null : node.get(field);
        return value != null && !value.isNull() && value.asBoolean(false);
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
        throw new IllegalStateException("无法定位仓库根目录（缺少 data/）");
    }
}
