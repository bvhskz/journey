package com.journey.domain.validation;

import com.journey.application.ReplacementCandidateLibrary;
import com.journey.domain.enums.RunStatus;
import com.journey.domain.validation.data.CategoryRule;
import com.journey.domain.validation.data.ClosedDate;
import com.journey.domain.validation.data.OpenPeriodInfo;
import com.journey.domain.validation.data.OpenSegment;
import com.journey.domain.validation.data.PoiKnowledge;
import com.journey.domain.validation.data.PriceRange;
import com.journey.domain.validation.data.RuleDataProvider;
import com.journey.domain.validation.engine.EngineConfig;
import com.journey.domain.validation.engine.ValidationEngine;
import com.journey.domain.validation.model.DayPlan;
import com.journey.domain.validation.model.Finding;
import com.journey.domain.validation.model.Origin;
import com.journey.domain.validation.model.PlanItem;
import com.journey.domain.validation.model.TripInput;
import com.journey.domain.validation.repair.RepairEngine;
import com.journey.domain.validation.repair.RepairOutcome;
import com.journey.domain.validation.repair.RepairTrace;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.BufferedReader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * B-4.6 补修-2：12-17 真实数据演示基线的本地离线实跑 runner。
 *
 * <p>口径（D 已确认）：本地快照 + 通勤 fixture（离线、确定性、无 Key/网络/DB），
 * 用 main 上<b>真实</b> {@link ValidationEngine} 产出 baseline findings，再用真实
 * {@link RepairEngine}（含 ScoringPolicy / ConvergenceGuard）实跑
 * {@code violation_samples.json} 的 C02/C03/C04/C05，记录可修复性与完整 trace。
 * <b>不使用 B 的参考模型</b>。
 *
 * <p>复现：{@code mvn -B -ntp -Dtest=B46BaselineRunner test}（见运行日志中的 RUN 段），
 * 或直接 {@code java -cp <test-classpath> com.journey.domain.validation.B46BaselineRunner <repoRoot>}。
 */
public final class B46BaselineRunner {

    private static final LocalTime DAY_START = LocalTime.of(9, 0);
    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    // 本地 CSV / fixture 数据
    private static final List<CategoryRule> CATEGORY_RULES = new ArrayList<>();
    private static final Map<String, Map<String, String>> KNOWLEDGE = new LinkedHashMap<>(); // id -> fields
    private static final Map<String, List<ClosedDate>> CLOSED_DATES = new HashMap<>(); // id -> closed dates
    private static final Map<String, String> KEY_BY_ID = new HashMap<>();
    private static final Map<String, Map<Integer, List<OpenRow>>> OPEN = new LinkedHashMap<>(); // poiKey -> wd -> rows
    private static final Map<String, Integer> LEGS = new HashMap<>(); // from>to -> minutes
    private static final Map<String, List<String>> POI_TAGS = new HashMap<>();
    private static final Map<String, List<String>> CATEGORY_TAGS = new HashMap<>();
    private static final Pattern CATEGORY_RULE_ROW = Pattern.compile(
            "^\\s*\\((\\d+),\\s*'([^']*)',\\s*'([^']*)',\\s*(\\d+),\\s*'([^']*)',\\s*(\\d+),\\s*(\\d+)");

    private B46BaselineRunner() {
    }

    public static void main(String[] args) throws Exception {
        Path repo = Path.of(args.length > 0 ? args[0] : ".").toAbsolutePath();
        loadAll(repo);
        runAll(repo);
    }

    // ------------------------------------------------------------------ 数据加载（纯本地）
    private static void loadAll(Path repo) throws Exception {
        CATEGORY_RULES.clear();
        CATEGORY_RULES.addAll(loadCategoryRules(repo));
        KNOWLEDGE.clear();
        CLOSED_DATES.clear();
        KEY_BY_ID.clear();
        OPEN.clear();
        LEGS.clear();
        POI_TAGS.clear();
        CATEGORY_TAGS.clear();

        // POI 知识：poi_knowledge_25条.csv
        for (String[] f : csvRows(repo.resolve("data/poi_knowledge_25条.csv"))) {
            Map<String, String> m = new HashMap<>();
            m.put("poi_key", f[0]);
            m.put("id", f[1]);
            m.put("name", f[2]);
            m.put("cat", f[4]);
            m.put("duration", f[6]);
            m.put("env", f[7]);
            m.put("pmin", f[8]);
            m.put("pmax", f[9]);
            KNOWLEDGE.put(f[1], m);
            KEY_BY_ID.put(f[1], f[0]);
            CLOSED_DATES.put(f[1], parseClosedDates(f.length > 5 ? f[5] : ""));
        }
        // 开放时段：poi_open_period_v3.csv + poi_open_period_15点.csv
        for (String name : List.of("poi_open_period_v3.csv", "poi_open_period_15点.csv")) {
            for (String[] f : csvRows(repo.resolve("data/" + name))) {
                if (f.length < 4) {
                    continue;
                }
                int wd = Integer.parseInt(f[1]);
                LocalTime open = LocalTime.parse(f[2]);
                LocalTime close = LocalTime.parse(f[3]);
                LocalTime last = (f.length > 4 && !f[4].isBlank()) ? LocalTime.parse(f[4]) : null;
                LocalDate validFrom = (f.length > 5 && !f[5].isBlank()) ? LocalDate.parse(f[5].trim()) : null;
                LocalDate validTo = (f.length > 6 && !f[6].isBlank()) ? LocalDate.parse(f[6].trim()) : null;
                OPEN.computeIfAbsent(f[0], k -> new HashMap<>())
                        .computeIfAbsent(wd, k -> new ArrayList<>())
                        .add(new OpenRow(new OpenSegment(open, close, last), validFrom, validTo));
            }
        }
        // 通勤 fixture
        JsonNode fixture = MAPPER.readTree(Files.readAllBytes(repo.resolve("data/commute_fixture.json")));
        for (JsonNode leg : fixture.path("legs")) {
            LEGS.put(leg.path("from").asString() + ">" + leg.path("to").asString(),
                    leg.path("minutes").asInt());
        }
        // tag mapping
        JsonNode tagMap = MAPPER.readTree(Files.readAllBytes(repo.resolve("data/tag_mapping.json")));
        readTags(tagMap.path("poiTags"), POI_TAGS);
        readTags(tagMap.path("categoryTags"), CATEGORY_TAGS);
    }

    private static void readTags(JsonNode node, Map<String, List<String>> out) {
        if (!node.isObject()) {
            return;
        }
        for (var e : node.properties()) {
            List<String> tags = new ArrayList<>();
            e.getValue().forEach(n -> tags.add(n.asString()));
            out.put(e.getKey(), tags);
        }
    }

    /** 从 V2 种子读取全部类别规则（与运行时 poi_category_rule 同一份数据）。 */
    private static List<CategoryRule> loadCategoryRules(Path repo) throws Exception {
        Path sql = repo.resolve("backend/src/main/resources/db/migration/V2__seed_category_rules.sql");
        List<CategoryRule> rules = new ArrayList<>();
        for (String line : Files.readAllLines(sql, StandardCharsets.UTF_8)) {
            Matcher m = CATEGORY_RULE_ROW.matcher(line);
            if (m.find()) {
                rules.add(new CategoryRule(
                        Long.parseLong(m.group(1)), m.group(2), m.group(3),
                        Integer.parseInt(m.group(4)), m.group(5),
                        Integer.parseInt(m.group(6)), Integer.parseInt(m.group(7))));
            }
        }
        if (rules.isEmpty()) {
            throw new IllegalStateException("No category rules parsed from " + sql);
        }
        return List.copyOf(rules);
    }

    /** 解析 poi_knowledge_25条.csv 的 closed_dates_json（数组 [{date, reason}]）。 */
    private static List<ClosedDate> parseClosedDates(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            JsonNode node = MAPPER.readTree(json);
            if (!node.isArray()) {
                return List.of();
            }
            List<ClosedDate> dates = new ArrayList<>();
            for (JsonNode item : node) {
                String date = item.path("date").asString("");
                if (!date.isBlank()) {
                    dates.add(new ClosedDate(LocalDate.parse(date.trim()),
                            item.path("reason").asString("")));
                }
            }
            return List.copyOf(dates);
        } catch (Exception ex) {
            return List.of();
        }
    }

    /** 极简 CSV 解析（支持引号），返回数据行（去表头）。 */
    private static List<String[]> csvRows(Path path) throws Exception {
        List<String[]> rows = new ArrayList<>();
        try (BufferedReader r = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            String line;
            boolean head = true;
            while ((line = r.readLine()) != null) {
                if (head) {
                    head = false;
                    continue;
                }
                if (line.isBlank()) {
                    continue;
                }
                rows.add(splitCsv(line));
            }
        }
        return rows;
    }

    private static String[] splitCsv(String line) {
        List<String> out = new ArrayList<>();
        StringBuilder sb = new StringBuilder();
        boolean q = false;
        for (int i = 0; i < line.length(); i++) {
            char ch = line.charAt(i);
            if (ch == '"') {
                if (q && i + 1 < line.length() && line.charAt(i + 1) == '"') {
                    sb.append('"');
                    i++;
                } else {
                    q = !q;
                }
            } else if (ch == ',' && !q) {
                out.add(sb.toString());
                sb.setLength(0);
            } else {
                sb.append(ch);
            }
        }
        out.add(sb.toString());
        return out.toArray(new String[0]);
    }

    // ------------------------------------------------------------------ 本地 provider
    private static RuleDataProvider localProvider() {
        return new RuleDataProvider() {
            @Override
            public List<CategoryRule> categoryRules() {
                return CATEGORY_RULES;
            }

            @Override
            public PoiKnowledge knowledgeOf(PlanItem item) {
                Map<String, String> k = KNOWLEDGE.get(item.amapPoiId());
                if (k == null) {
                    return null;
                }
                PriceRange price = null;
                if (!k.get("pmin").isBlank() && !k.get("pmax").isBlank()) {
                    price = new PriceRange(new BigDecimal(k.get("pmin")), new BigDecimal(k.get("pmax")));
                }
                return new PoiKnowledge(k.get("id"), k.get("name"), k.get("cat"),
                        k.get("duration").isBlank() ? null : Integer.parseInt(k.get("duration")),
                        k.get("env"), CLOSED_DATES.getOrDefault(k.get("id"), List.of()), price);
            }

            @Override
            public OpenPeriodInfo openPeriodOf(PlanItem item, LocalDate date) {
                String id = item.amapPoiId();
                for (ClosedDate closed : CLOSED_DATES.getOrDefault(id, List.of())) {
                    if (date.equals(closed.date())) {
                        return OpenPeriodInfo.closedDay("closed_date");
                    }
                }
                String key = KEY_BY_ID.get(id);
                if (key == null) {
                    return null;
                }
                int wd = date.getDayOfWeek().getValue();
                List<OpenRow> rows = OPEN.getOrDefault(key, Map.of()).get(wd);
                if (rows == null || rows.isEmpty()) {
                    boolean any = OPEN.containsKey(key);
                    return any ? OpenPeriodInfo.closedDay("weekly_closed") : null;
                }
                List<OpenSegment> segs = new ArrayList<>();
                for (OpenRow row : rows) {
                    if (row.validOn(date)) {
                        segs.add(row.segment());
                    }
                }
                if (segs.isEmpty()) {
                    return OpenPeriodInfo.closedDay("outside_validity");
                }
                return new OpenPeriodInfo(false, List.copyOf(segs), "local_csv");
            }

            @Override
            public Integer commuteMinutes(TripInput trip, DayPlan day, PlanItem previous, PlanItem current) {
                if (trip.origin() == null) {
                    return null;
                }
                String from = previous == null ? "ORIGIN" : pid(previous);
                String to = pid(current);
                return LEGS.get(from + ">" + to); // null = 无路径（与 D 2.7 口径一致）
            }

            @Override
            public Set<String> tagsOf(PlanItem item) {
                if (item.tags() != null && !item.tags().isEmpty()) {
                    return Set.copyOf(item.tags());
                }
                List<String> byPoi = POI_TAGS.get(item.amapPoiId());
                if (byPoi != null && !byPoi.isEmpty()) {
                    return Set.copyOf(byPoi);
                }
                String cat = KNOWLEDGE.getOrDefault(item.amapPoiId(), Map.of()).get("cat");
                List<String> byCat = CATEGORY_TAGS.get(cat);
                return byCat == null ? Set.of() : Set.copyOf(byCat);
            }
        };
    }

    private static String pid(PlanItem item) {
        return item.amapPoiId() == null ? "name:" + item.poiName() : item.amapPoiId();
    }

    static int categoryRuleCount() {
        return CATEGORY_RULES.size();
    }

    static List<ClosedDate> closedDatesOf(String amapPoiId) {
        return CLOSED_DATES.getOrDefault(amapPoiId, List.of());
    }

    // ------------------------------------------------------------------ TripInput 构造
    private static TripInput buildTrip(JsonNode c) {
        JsonNode trip = c.path("trip");
        JsonNode input = c.path("trip_input");
        LocalDate startDate = LocalDate.parse(trip.path("startDate").asString());
        Origin origin = trip.has("origin") && !trip.path("origin").isNull()
                ? new Origin(trip.path("origin").path("name").asString(),
                        trip.path("origin").path("lng").asDouble(),
                        trip.path("origin").path("lat").asDouble())
                : null;
        List<String> tripTags = new ArrayList<>();
        trip.path("tags").forEach(n -> tripTags.add(n.asString()));
        String transport = trip.path("transportMode").asString("TRANSIT");

        Map<Integer, JsonNode> dayDefs = new LinkedHashMap<>();
        for (JsonNode d : input.path("days")) {
            dayDefs.put(d.path("dayNo").asInt(), d);
        }
        List<DayPlan> days = new ArrayList<>();
        Map<Integer, List<PlanItem>> itemsByDay = new LinkedHashMap<>();
        for (JsonNode it : input.path("items")) {
            int day = it.path("dayNo").asInt();
            Map<String, String> k = KNOWLEDGE.getOrDefault(it.path("amapPoiId").asString(), Map.of());
            List<String> tags = new ArrayList<>();
            JsonNode hints = c.path("engine_hints").get(it.path("amapPoiId").asString());
            if (hints != null && hints.path("tags").isArray()) {
                hints.path("tags").forEach(n -> tags.add(n.asString()));
            }
            LocalTime req = it.has("requestedStartTime") && !it.path("requestedStartTime").isNull()
                    ? LocalTime.parse(it.path("requestedStartTime").asString()) : null;
            PlanItem item = new PlanItem(
                    (long) it.path("orderNo").asInt(), it.path("orderNo").asInt(),
                    it.path("amapPoiId").asString(), it.path("poiName").asString(),
                    it.path("lng").asDouble(), it.path("lat").asDouble(),
                    k.get("cat"), null, null,
                    hints != null && hints.has("durationMin") ? hints.path("durationMin").asInt() : null,
                    "demo_snapshot",
                    hints != null && hints.has("environment") ? hints.path("environment").asString() : null,
                    req, null, null,
                    it.path("transportMode").asString(transport),
                    it.path("fixedBooking").asBoolean(false), it.path("mustVisit").asBoolean(false),
                    tags);
            itemsByDay.computeIfAbsent(day, x -> new ArrayList<>()).add(item);
        }
        for (Map.Entry<Integer, JsonNode> e : dayDefs.entrySet()) {
            LocalTime start = e.getValue().has("dayStartTime")
                    ? LocalTime.parse(e.getValue().path("dayStartTime").asString()) : DAY_START;
            days.add(new DayPlan(e.getKey(), startDate.plusDays(e.getKey() - 1L), start,
                    itemsByDay.getOrDefault(e.getKey(), List.of())));
        }
        return new TripInput(null, trip.path("destinationCity").asString(), trip.path("pace").asString(),
                trip.path("budgetMin").asInt(), trip.path("budgetMax").asInt(), tripTags, origin,
                transport, days);
    }

    // ------------------------------------------------------------------ 实跑
    /** 供测试复用：对 C02-C05 实跑，返回按 caseId 索引的 outcome 文本摘要。 */
    public static Map<String, String> runAll(Path repo) throws Exception {
        loadAll(repo);
        JsonNode samples = MAPPER.readTree(Files.readAllBytes(
                repo.resolve("data/violation_samples.json")));
        RuleDataProvider provider = localProvider();
        ValidationEngine validator = new ValidationEngine(EngineConfig.defaults());
        ReplacementCandidateLibrary candidates =
                new ReplacementCandidateLibrary(MAPPER);
        RepairEngine repair = new RepairEngine(EngineConfig.defaults(), provider, candidates);

        Map<String, String> summaries = new LinkedHashMap<>();
        System.out.println("=== B-4.6 真实引擎离线实跑（ValidationEngine + RepairEngine，无 Key/网络/DB） ===");
        for (JsonNode c : samples.path("cases")) {
            String caseId = c.path("caseId").asString();
            if (!List.of("C02_CLOSED_MONDAY", "C03_LUNCH_SEGMENT",
                    "C04_LAST_ENTRY", "C05_DAYSPAN_FAIL").contains(caseId)) {
                continue;
            }
            TripInput trip = buildTrip(c);
            List<Finding> baseline = validator.validate(trip, provider).findings();
            RepairOutcome out = repair.repair(trip, baseline);

            StringBuilder sb = new StringBuilder();
            sb.append("case=").append(caseId).append(" date=").append(c.path("date").asString());
            sb.append(" baseline=").append(metrics(out.baselineMetrics()));
            sb.append(" final=").append(metrics(out.finalMetrics()));
            sb.append(" status=").append(out.status()).append(" stop=").append(out.stopReason());
            sb.append(" iterations=").append(out.iterations());
            sb.append(" traceSize=").append(out.trace().size());
            sb.append(" trace=[");
            for (int i = 0; i < out.trace().size(); i++) {
                RepairTrace t = out.trace().get(i);
                if (i > 0) {
                    sb.append(';');
                }
                sb.append(t.iteration()).append('|')
                        .append(t.actionCode().name()).append('|')
                        .append(target(t)).append('|')
                        .append(t.failCountBefore()).append("->").append(t.failCountAfter()).append('|')
                        .append(t.weightedPenaltyBefore()).append("->").append(t.weightedPenaltyAfter()).append('|')
                        .append(t.scoreBefore()).append("->").append(t.scoreAfter()).append('|')
                        .append(t.accepted()).append('|').append(t.reason());
            }
            sb.append(']');
            summaries.put(caseId, sb.toString());

            System.out.println("--- " + sb);
            System.out.println("    baselineFindings(fail/warn):");
            for (Finding f : baseline) {
                String ref = f.itemRef() == null ? "trip"
                        : "d" + f.itemRef().dayNo() + "#" + f.itemRef().orderNo();
                if (f.level().name().equals("FAIL") || f.level().name().equals("WARN")) {
                    System.out.println("      " + f.ruleCode().getCode() + "\t" + f.level()
                            + "\tp=" + f.penalty() + "\t" + ref);
                }
            }
            System.out.println("    trace:");
            System.out.println("      it  action                       target  fail b→a   wp b→a  score b→a  acc  reason");
            for (RepairTrace t : out.trace()) {
                String target = target(t);
                System.out.printf("      %2d  %-24s %-8s %2d→%-2d  %3d→%-3d  %3d→%-3d  %-5s %s%n",
                        t.iteration(), t.actionCode().name(), target,
                        t.failCountBefore(), t.failCountAfter(),
                        t.weightedPenaltyBefore(), t.weightedPenaltyAfter(),
                        t.scoreBefore(), t.scoreAfter(), t.accepted(), t.reason());
            }
        }
        return summaries;
    }

    private static String target(RepairTrace t) {
        return t.targetItem() == null ? "-"
                : ("d" + t.targetItem().dayNo() + "#" + t.targetItem().orderNo());
    }

    private static String metrics(
            com.journey.domain.validation.repair.RepairMetrics m) {
        return "{fail=" + m.failCount() + ",wp=" + m.weightedPenalty()
                + ",capped=" + m.cappedPenalty() + ",score=" + m.score() + "}";
    }

    /** 开放时段行及其有效期（valid_from/valid_to 为空表示不限）。 */
    private record OpenRow(OpenSegment segment, LocalDate validFrom, LocalDate validTo) {
        boolean validOn(LocalDate date) {
            return (validFrom == null || !date.isBefore(validFrom))
                    && (validTo == null || !date.isAfter(validTo));
        }
    }
}
