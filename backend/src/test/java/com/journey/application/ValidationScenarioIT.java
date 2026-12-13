package com.journey.application;

import com.journey.api.dto.FindingDto;
import com.journey.api.dto.ItemRefDto;
import com.journey.api.dto.JobAcceptedDto;
import com.journey.api.dto.JobStatusDto;
import com.journey.api.dto.OriginDto;
import com.journey.api.dto.ReportDto;
import com.journey.api.dto.TripCreateReq;
import com.journey.api.dto.TripDto;
import com.journey.api.dto.TripItemsUpdateReq;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 真实引擎端到端集成测试：B 的 2.6 全部场景经应用服务提交 → 轮询 → 报告，
 * 断言每条 finding 的 {@code ruleCode} / {@code level} / {@code itemRef} 与 expected 一致。
 *
 * <p><b>与 {@code ValidationJobRunnerIT} 的区别</b>：那里 mock 编排器只测 Runner 机制；
 * 这里<b>不 mock</b>，走真实 {@code RuleSetOrchestrator} + 真实数据库 + Flyway 种子。
 *
 * <p><b>场景来源</b>：{@code data/violation_samples.json}（打包到 {@code classpath:demo/}）。
 * {@code C12_REQUEST_TIME}（R2.2 请求时刻冲突）阶段二引擎不实现，跳过。
 *
 * <p><b>执行方式</b>（需 MySQL，<b>不进默认 CI</b>）：
 * <pre>
 * cd backend
 * $env:DB_URL = "jdbc:mysql://localhost:3307/journey?..."
 * $env:DB_PASSWORD = "&lt;your-db-password&gt;"
 * mvn test -Dtest=ValidationScenarioIT
 * </pre>
 */
@Tag("mysql")
@SpringBootTest
@ActiveProfiles("mysql-it")
// B 的 12 个场景的期望值基于【本地数据】构造，这里关闭联网规则开关回到本地口径；
// 真实联网路径由 NetworkStageVisibilityTest + NetworkSwitchIndependenceTest + 手工冒烟覆盖。
@TestPropertySource(properties = {
        "rules.switches.R1.1=false",
        "rules.switches.R1.2=false",
        "rules.switches.R2.1=false",
        "rules.switches.R2.2=false"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class ValidationScenarioIT {

    /**
     * 把「今天」固定到样本数据所在日期（2026-12-12），
     * 使 C02 周一闭馆等依赖具体星期/日期的场景长年稳定。
     *
     * <p>只替换本测试的 {@code Clock} bean，不改变生产行为。
     */
    @org.springframework.boot.test.context.TestConfiguration
    static class FixedClockConfig {
        @org.springframework.context.annotation.Bean
        @org.springframework.context.annotation.Primary
        java.time.Clock fixedClock() {
            return java.time.Clock.fixed(
                    java.time.Instant.parse("2026-12-12T01:00:00Z"),
                    java.time.ZoneId.of("Asia/Shanghai"));
        }
    }


    private static final String SAMPLES = "/demo/violation_samples.json";

    /** B 样本中最早的起始日期；测试运行时把它对齐到「今天」以免跨天失效。 */
    private static final LocalDate EARLIEST_SAMPLE_DATE = LocalDate.of(2026, 12, 12);

    /** 阶段二引擎不实现 R2.2，对应场景跳过。 */
    private static final String SKIP_CASE = "C12_REQUEST_TIME";

    private static final Set<String> TERMINAL =
            Set.of("DONE", "PARTIAL", "FAILED", "CANCELLED");

    @Autowired
    private TripAppService tripAppService;

    @Autowired
    private TripItemAppService tripItemAppService;

    @Autowired
    private ValidationJobService jobService;

    @Autowired
    private ReportAppService reportAppService;

    @Autowired
    private ObjectMapper objectMapper;

    // ---------------------------------------------------------------- 主用例

    @Test
    void allScenariosMatchExpectedFindings() throws Exception {
        List<ScenarioCase> cases = loadCases();
        assertThat(cases).isNotEmpty();

        List<String> failures = new ArrayList<>();
        int checked = 0;
        int skipped = 0;

        for (ScenarioCase scenario : cases) {
            if (SKIP_CASE.equals(scenario.caseId())) {
                skipped++;
                continue;
            }
            List<String> mismatches = runAndCompare(scenario);
            if (!mismatches.isEmpty()) {
                failures.add("[" + scenario.caseId() + "]\n    "
                        + String.join("\n    ", mismatches));
            }
            checked++;
        }

        assertThat(failures)
                .withFailMessage("场景与 expected 不一致（检查 %d 个，跳过 %d 个）：%n%n%s",
                        checked, skipped, String.join("\n\n", failures))
                .isEmpty();
    }

    // ---------------------------------------------------------------- 单场景执行

    private List<String> runAndCompare(ScenarioCase scenario) throws Exception {
        List<String> problems = new ArrayList<>();

        // 1) 建行程
        TripDto trip = tripAppService.create(toTripReq(scenario.trip()));
        Long tripId = trip.id();

        // 2) 覆盖式写入行程项（lock=true → READY）
        tripItemAppService.updateItems(tripId, toItemsReq(scenario.tripInput()));

        // 3) 触发校验并等终态
        JobAcceptedDto accepted = jobService.submit(tripId, false);
        JobStatusDto job = awaitTerminal(accepted.jobId());
        String status = String.valueOf(job.status());
        if (!"DONE".equals(status)) {
            problems.add("任务未正常结束：status=" + status + " errorCode=" + job.errorCode());
            return problems;
        }

        // 4) 取报告
        ReportDto report = reportAppService.getReport(tripId, null);
        List<FindingDto> actual = report.findings();

        // 5) 按 (ruleCode, itemRef) 建索引后逐条比对
        Map<String, List<FindingDto>> pool = new LinkedHashMap<>();
        for (FindingDto f : actual) {
            pool.computeIfAbsent(keyOf(f.ruleCode().getCode(), f.itemRef()), k -> new ArrayList<>())
                    .add(f);
        }

        for (ExpectedFinding exp : scenario.expected()) {
            String key = keyOf(exp.ruleCode(), exp.itemRef());
            List<FindingDto> candidates = pool.get(key);
            if (candidates == null || candidates.isEmpty()) {
                problems.add("缺少 finding " + key + "（expected " + exp.level() + "）");
                continue;
            }
            FindingDto matched = candidates.remove(0);
            if (!exp.level().equals(String.valueOf(matched.level()))) {
                problems.add(key + " level 不符：expected=" + exp.level()
                        + " actual=" + matched.level()
                        + " evidence=" + matched.evidence());
            }
        }
        return problems;
    }

    private static String keyOf(String ruleCode, ItemRefDto ref) {
        return ruleCode + "@" + (ref == null ? "trip" : ref.dayNo() + "#" + ref.orderNo());
    }

    private JobStatusDto awaitTerminal(Long jobId) throws InterruptedException {
        JobStatusDto job = null;
        for (int i = 0; i < 200; i++) {
            job = jobService.getJob(jobId);
            if (TERMINAL.contains(String.valueOf(job.status()))) {
                return job;
            }
            Thread.sleep(50);
        }
        assertThat(job).isNotNull();
        return job;
    }

    // ---------------------------------------------------------------- 数据转换

    private TripCreateReq toTripReq(JsonNode trip) {
        return new TripCreateReq(
                text(trip, "destinationCity"),
                localDate(trip, "startDate"),
                intOrNull(trip, "days"),
                text(trip, "pace"),
                intOrNull(trip, "budgetMin"),
                intOrNull(trip, "budgetMax"),
                stringList(trip.get("tags")),
                toOriginDto(trip.get("origin")),
                text(trip, "transportMode"));
    }

    /** B 样本的 {@code trip.origin} 必须透传，否则通勤无法计算、R2.4 全判 MISSING_ORIGIN。 */
    private OriginDto toOriginDto(JsonNode origin) {
        if (origin == null || origin.isNull() || !origin.isObject()) {
            return null;
        }
        String name = text(origin, "name");
        Double lng = doubleOrNull(origin, "lng");
        Double lat = doubleOrNull(origin, "lat");
        if (name == null && lng == null && lat == null) {
            return null;
        }
        return new OriginDto(name, lng, lat);
    }

    private TripItemsUpdateReq toItemsReq(JsonNode tripInput) {
        List<TripItemsUpdateReq.DayInput> days = new ArrayList<>();
        JsonNode daysNode = tripInput.get("days");
        if (daysNode != null) {
            for (JsonNode day : daysNode) {
                days.add(new TripItemsUpdateReq.DayInput(
                        intOrNull(day, "dayNo"), text(day, "dayStartTime")));
            }
        }
        List<TripItemsUpdateReq.ItemInput> items = new ArrayList<>();
        JsonNode itemsNode = tripInput.get("items");
        if (itemsNode != null) {
            for (JsonNode item : itemsNode) {
                items.add(new TripItemsUpdateReq.ItemInput(
                        intOrNull(item, "dayNo"),
                        intOrNull(item, "orderNo"),
                        text(item, "amapPoiId"),
                        text(item, "poiName"),
                        doubleOrNull(item, "lng"),
                        doubleOrNull(item, "lat"),
                        text(item, "requestedStartTime"),
                        intOrNull(item, "declaredCommuteMin"),
                        text(item, "transportMode"),
                        boolOrNull(item, "fixedBooking"),
                        boolOrNull(item, "mustVisit")));
            }
        }
        return new TripItemsUpdateReq(days, items, Boolean.TRUE);
    }

    // ---------------------------------------------------------------- JSON 读取

    private List<ScenarioCase> loadCases() throws IOException {
        try (InputStream in = getClass().getResourceAsStream(SAMPLES)) {
            assertThat(in)
                    .withFailMessage("缺少 %s，请确认 pom 的 copy-demo-data 已执行", SAMPLES)
                    .isNotNull();
            JsonNode root = objectMapper.readTree(in);
            List<ScenarioCase> result = new ArrayList<>();
            for (JsonNode node : root.get("cases")) {
                List<ExpectedFinding> expected = new ArrayList<>();
                for (JsonNode f : node.path("expected").path("findings")) {
                    JsonNode ref = f.get("itemRef");
                    expected.add(new ExpectedFinding(
                            f.path("ruleCode").asString(""),
                            f.path("level").asString(""),
                            ref == null || ref.isNull() ? null
                                    : new ItemRefDto(intOrNull(ref, "dayNo"),
                                    intOrNull(ref, "orderNo"))));
                }
                result.add(new ScenarioCase(
                        node.path("caseId").asString(""),
                        node.path("trip"),
                        node.path("trip_input"),
                        expected));
            }
            return result;
        }
    }

    private record ScenarioCase(String caseId, JsonNode trip, JsonNode tripInput,
                                List<ExpectedFinding> expected) {
    }

    private record ExpectedFinding(String ruleCode, String level, ItemRefDto itemRef) {
    }

    // ---------------------------------------------------------------- JsonNode 助手

    private static String text(JsonNode node, String field) {
        JsonNode v = node == null ? null : node.get(field);
        return v == null || v.isNull() ? null : v.asString(null);
    }

    private static Integer intOrNull(JsonNode node, String field) {
        JsonNode v = node == null ? null : node.get(field);
        return v == null || v.isNull() ? null : v.asInt();
    }

    private static Double doubleOrNull(JsonNode node, String field) {
        JsonNode v = node == null ? null : node.get(field);
        return v == null || v.isNull() ? null : v.asDouble();
    }

    private static Boolean boolOrNull(JsonNode node, String field) {
        JsonNode v = node == null ? null : node.get(field);
        return v == null || v.isNull() ? null : v.asBoolean();
    }

    private static List<String> stringList(JsonNode node) {
        if (node == null || !node.isArray()) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        for (JsonNode n : node) {
            String v = n.asString(null);
            if (v != null) {
                result.add(v);
            }
        }
        return result;
    }

    private static LocalDate localDate(JsonNode node, String field) {
        String v = text(node, field);
        return v == null ? null : LocalDate.parse(v);
    }
}