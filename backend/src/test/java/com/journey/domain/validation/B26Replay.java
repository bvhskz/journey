package com.journey.domain.validation;

import com.journey.domain.validation.data.CategoryRule;
import com.journey.domain.validation.data.ClosedDate;
import com.journey.domain.validation.data.OpenPeriodInfo;
import com.journey.domain.validation.data.OpenSegment;
import com.journey.domain.validation.data.PoiKnowledge;
import com.journey.domain.validation.data.PriceRange;
import com.journey.domain.validation.data.RuleDataProvider;
import com.journey.domain.validation.engine.ValidationEngine;
import com.journey.domain.validation.engine.ValidationResult;
import com.journey.domain.validation.model.DayPlan;
import com.journey.domain.validation.model.Finding;
import com.journey.domain.validation.model.Origin;
import com.journey.domain.validation.model.PlanItem;
import com.journey.domain.validation.model.TripInput;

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

/**
 * B-2.6 复验工具：读取 Python 预处理出的扁平 TSV（replay_input.tsv），
 * 用 B-2.2 CSV 数据搭内存 provider，实跑 ValidationEngine 打印真实 findings。
 * 只读 JDK 标准库，不依赖 Jackson。
 */
public class B26Replay {

    static Path repo;
    static Map<String, Map<String, String>> knowledge = new LinkedHashMap<>(); // amapPoiId -> fields
    static Map<String, List<OpenSegment>> openByKeyDay = new LinkedHashMap<>(); // poi_key|weekday
    static Map<String, String> keyById = new HashMap<>();
    static Map<String, String> idByKey = new HashMap<>();

    public static void main(String[] args) throws Exception {
        Map<String, List<Finding>> results = runAll(Path.of(args.length > 0 ? args[0] : "."));
        for (Map.Entry<String, List<Finding>> e : results.entrySet()) {
            printFindings(e.getKey(), e.getValue());
        }
    }

    /** 供 B26ScenarioTest 复用：加载 B 的 CSV/TSV 并对全部场景实跑引擎。 */
    public static Map<String, List<Finding>> runAll(Path repoRoot) throws Exception {
        repo = repoRoot.toAbsolutePath();
        knowledge.clear();
        openByKeyDay.clear();
        keyById.clear();
        idByKey.clear();
        loadKnowledge();
        loadOpenPeriods();
        return replayAll();
    }

    static String[] splitCsv(String line) {
        List<String> out = new ArrayList<>();
        StringBuilder sb = new StringBuilder();
        boolean q = false;
        for (int i = 0; i < line.length(); i++) {
            char ch = line.charAt(i);
            if (ch == '"') {
                if (q && i + 1 < line.length() && line.charAt(i + 1) == '"') { sb.append('"'); i++; }
                else q = !q;
            } else if (ch == ',' && !q) { out.add(sb.toString()); sb.setLength(0); }
            else sb.append(ch);
        }
        out.add(sb.toString());
        return out.toArray(new String[0]);
    }

    static void loadKnowledge() throws Exception {
        try (BufferedReader r = Files.newBufferedReader(repo.resolve("data/poi_knowledge_15条.csv"), StandardCharsets.UTF_8)) {
            String line; boolean head = true;
            while ((line = r.readLine()) != null) {
                if (head) { head = false; continue; }
                if (line.isBlank()) continue;
                String[] f = splitCsv(line);
                if (f.length < 10) continue;
                Map<String, String> m = new HashMap<>();
                m.put("poi_key", f[0]); m.put("id", f[1]); m.put("name", f[2]);
                m.put("cat", f[4]); m.put("duration", f[6]); m.put("env", f[7]);
                m.put("pmin", f[8]); m.put("pmax", f[9]);
                knowledge.put(f[1], m);
                keyById.put(f[1], f[0]);
                idByKey.put(f[0], f[1]);
            }
        }
    }

    static void loadOpenPeriods() throws Exception {
        try (BufferedReader r = Files.newBufferedReader(repo.resolve("data/poi_open_period_15点.csv"), StandardCharsets.UTF_8)) {
            String line; boolean head = true;
            while ((line = r.readLine()) != null) {
                if (head) { head = false; continue; }
                if (line.isBlank()) continue;
                String[] f = splitCsv(line);
                if (f.length < 5) continue;
                String key = f[0] + "|" + f[1];
                openByKeyDay.computeIfAbsent(key, k -> new ArrayList<>()).add(
                        new OpenSegment(LocalTime.parse(f[2]), LocalTime.parse(f[3]),
                                f[4].isBlank() ? null : LocalTime.parse(f[4])));
            }
        }
    }

    static List<String[]> readTsv(String name) throws Exception {
        List<String[]> rows = new ArrayList<>();
        try (BufferedReader r = Files.newBufferedReader(repo.resolve("data").resolve(name), StandardCharsets.UTF_8)) {
            String line; boolean head = true;
            while ((line = r.readLine()) != null) {
                if (head) { head = false; continue; }
                if (line.isBlank()) continue;
                rows.add(line.split("\t", -1));
            }
        }
        return rows;
    }

    static Map<String, List<Finding>> replayAll() throws Exception {
        // trip 行: caseId, pace, bmin, bmax, originYn, tags(|), transport
        Map<String, String[]> trips = new LinkedHashMap<>();
        for (String[] r : readTsv("replay_trips.tsv")) trips.put(r[0], r);
        // day 行: caseId, dayNo, date, dayStart
        Map<String, List<String[]>> days = new LinkedHashMap<>();
        for (String[] r : readTsv("replay_days.tsv")) days.computeIfAbsent(r[0], k -> new ArrayList<>()).add(r);
        // item 行: caseId, dayNo, orderNo, pid, name, lng, lat, cat, tags(|), duration, env, reqStart, fixed, must
        Map<String, List<String[]>> items = new LinkedHashMap<>();
        for (String[] r : readTsv("replay_items.tsv")) items.computeIfAbsent(r[0], k -> new ArrayList<>()).add(r);
        // leg 行: caseId, from, to, minutes
        Map<String, Map<String, Integer>> legs = new LinkedHashMap<>();
        for (String[] r : readTsv("replay_legs.tsv")) legs.computeIfAbsent(r[0], k -> new HashMap<>()).put(r[1] + ">" + r[2], Integer.parseInt(r[3]));

        Map<String, List<Finding>> results = new LinkedHashMap<>();
        for (Map.Entry<String, String[]> e : trips.entrySet()) {
            String caseId = e.getKey();
            String[] t = e.getValue();
            String pace = t[1];
            Integer bmin = t[2].isBlank() ? null : Integer.parseInt(t[2]);
            Integer bmax = t[3].isBlank() ? null : Integer.parseInt(t[3]);
            boolean originYn = "1".equals(t[4]);
            List<String> tags = t[5].isBlank() ? List.of() : List.of(t[5].split("\\|"));
            String transport = t[6].isBlank() ? "TRANSIT" : t[6];
            Origin origin = originYn ? new Origin("广州南站", 113.269, 22.988) : null;

            List<DayPlan> dayPlans = new ArrayList<>();
            for (String[] d : days.getOrDefault(caseId, List.of())) {
                int dno = Integer.parseInt(d[1]);
                LocalDate date = LocalDate.parse(d[2]);
                LocalTime start = LocalTime.parse(d[3]);
                List<PlanItem> its = new ArrayList<>();
                for (String[] it : items.getOrDefault(caseId, List.of())) {
                    if (Integer.parseInt(it[1]) != dno) continue;
                    String pid = it[3];
                    List<String> itags = it[8].isBlank() ? List.of() : List.of(it[8].split("\\|"));
                    int duration = it[9].isBlank() ? 90 : Integer.parseInt(it[9]);
                    String env = it[10].isBlank() ? "UNKNOWN" : it[10];
                    LocalTime req = it[11].isBlank() ? null : LocalTime.parse(it[11]);
                    Map<String, String> k = knowledge.get(pid);
                    its.add(new PlanItem(
                            (long) Integer.parseInt(it[2]), Integer.parseInt(it[2]), pid, it[4],
                            it[5].isBlank() ? null : Double.parseDouble(it[5]),
                            it[6].isBlank() ? null : Double.parseDouble(it[6]),
                            it[7].isBlank() ? null : it[7], null, null, duration,
                            k != null ? "poi_knowledge" : "fallback_rule", env, req, null, 10,
                            transport,
                            "1".equals(it[12]), "1".equals(it[13]), itags));
                }
                dayPlans.add(new DayPlan(dno, date, start, its));
            }
            TripInput input = new TripInput(null, "广州", pace, bmin, bmax, tags, origin, transport, dayPlans);
            RuleDataProvider provider = buildProvider(legs.getOrDefault(caseId, Map.of()));
            ValidationResult result = new ValidationEngine().validate(input, provider);
            results.put(caseId, result.findings());
        }
        return results;
    }

    static void printFindings(String caseId, List<Finding> findings) {
        System.out.println("=== " + caseId + " ===");
        for (Finding f : findings) {
            String ref = f.itemRef() == null ? "trip" : ("d" + f.itemRef().dayNo() + "#" + f.itemRef().orderNo());
            String reason = f.evidence() != null && f.evidence().containsKey("reason") ? String.valueOf(f.evidence().get("reason")) : "";
            StringBuilder extra = new StringBuilder();
            for (String key : new String[]{"index", "daySpan", "actual", "best", "coverage", "perCapita"}) {
                if (f.evidence() != null && f.evidence().containsKey(key)) extra.append(" ").append(key).append("=").append(f.evidence().get(key));
            }
            System.out.printf("  %s\t%s\t%d\t%s\t%s%s%n",
                    f.ruleCode().getCode(), f.level(), f.penalty(), ref, reason, extra);
        }
    }

    static RuleDataProvider buildProvider(Map<String, Integer> caseLegs) {
        return new RuleDataProvider() {
            @Override public List<CategoryRule> categoryRules() {
                return List.of(
                        new CategoryRule(1L, "museum_art", "1401|1402|1404|博物馆|美术馆|展览馆", 120, "INDOOR", 100, 90),
                        new CategoryRule(2L, "garden_park", "1101|公园|园林|植物园|动物园", 90, "OUTDOOR", 80, 90),
                        new CategoryRule(3L, "historic_street", "特色街区|历史街区|古镇|老街|文化街区", 90, "OUTDOOR", 80, 90),
                        new CategoryRule(4L, "temple_tower", "110205|110206|110207|寺庙|道观|教堂|回教寺|塔", 45, "OUTDOOR", 70, 90),
                        new CategoryRule(7L, "unknown_fallback", "", 90, "UNKNOWN", 0, 90));
            }
            @Override public PoiKnowledge knowledgeOf(PlanItem item) {
                Map<String, String> k = knowledge.get(item.amapPoiId());
                if (k == null) return null;
                PriceRange price = null;
                if (k.get("pmin") != null && !k.get("pmin").isBlank())
                    price = new PriceRange(new BigDecimal(k.get("pmin")), new BigDecimal(k.get("pmax")));
                return new PoiKnowledge(k.get("id"), k.get("name"), k.get("cat"),
                        k.get("duration") != null && !k.get("duration").isBlank() ? Integer.parseInt(k.get("duration")) : null,
                        k.get("env"), List.<ClosedDate>of(), price);
            }
            @Override public OpenPeriodInfo openPeriodOf(PlanItem item, LocalDate date) {
                String key = keyById.get(item.amapPoiId());
                if (key == null) return null;
                int wd = date.getDayOfWeek().getValue();
                List<OpenSegment> segs = openByKeyDay.get(key + "|" + wd);
                if (segs == null || segs.isEmpty()) {
                    boolean any = openByKeyDay.keySet().stream().anyMatch(s -> s.startsWith(key + "|"));
                    return any ? OpenPeriodInfo.closedDay("weekly_closed") : null;
                }
                return new OpenPeriodInfo(false, segs, "fixture");
            }
            @Override public Integer commuteMinutes(TripInput trip, DayPlan day, PlanItem previous, PlanItem current) {
                // 与 D 2.7 JpaRuleDataProvider 一致：缺 origin 视为路径失败（返回 null）
                if (trip.origin() == null) return null;
                String from = previous == null ? "ORIGIN" : (previous.amapPoiId() != null ? previous.amapPoiId() : "name:" + previous.poiName());
                String to = current.amapPoiId() != null ? current.amapPoiId() : "name:" + current.poiName();
                Integer m = caseLegs.get(from + ">" + to);
                if (m == null) m = caseLegs.get("name:" + (previous == null ? "广州南站" : previous.poiName()) + ">name:" + current.poiName());
                return m; // null = 路径失败
            }
            @Override public Set<String> tagsOf(PlanItem item) {
                return item.tags() == null ? Set.of() : Set.copyOf(item.tags());
            }
        };
    }
}
