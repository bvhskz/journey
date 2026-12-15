package com.journey.domain.validation;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * B-4.6 样本回测（PR #37 返修版）：以与 {@code data/phase4_backtest.py} 一致的参考模型 replay
 * {@code data/repair_samples.json}，断言 6 个契约结构样本的收敛/护栏口径与逐轮轨迹（RepairTraceEntry），
 * 并校验 {@code data/replacement_candidates.json} 的候选结构约束。
 *
 * <p>返修对齐（A 的《B-4.6 验收返修清单》2026-12-14）：
 * <ul>
 *   <li>P0-2：只自动接受 MVP 四动作（REPLACE_POI/MOVE_TO_OPEN/REOPTIMIZE_ROUTE/DELETE_ITEM），非 MVP 仅建议；</li>
 *   <li>P0-3：tripRules 仅 R4.1，R4.2 按 (rule,day) 计数、同日≤2；</li>
 *   <li>P0-4：items/findings 为契约结构（itemRef/ruleVersion/penalty/capped、amapPoiId/poiName）；</li>
 *   <li>P1-3：断言 expected.trace 的逐轮 before/after/accepted/reason。</li>
 * </ul>
 * 本测试无数据库、无网络、无 Key，进 CI；与 Python 脚本互为交叉验证。
 */
class B46ReplayTest {

    private static final Map<String, Integer> DEF_PENALTY = Map.ofEntries(
            Map.entry("R1.1", 18), Map.entry("R1.2", 5), Map.entry("R2.1", 4),
            Map.entry("R2.2", 12), Map.entry("R2.3", 12), Map.entry("R2.4", 10),
            Map.entry("R3.1", 5), Map.entry("R3.2", 3), Map.entry("R4.1", 3),
            Map.entry("R4.2", 4), Map.entry("W1", 4), Map.entry("UNKNOWN_CATEGORY", 2));
    private static final List<String> DEF_HASH_KEYS =
            List.of("dayNo", "orderNo", "amapPoiId", "requestedStartTime", "transportMode");
    private static final Set<String> COUNTED = Set.of("WARN", "FAIL");
    private static final String[] HEX = "0123456789abcdef".split("");
    private static final List<String> TRACE_KEYS = List.of(
            "iteration", "actionCode", "targetItem", "failCountBefore", "failCountAfter",
            "weightedPenaltyBefore", "weightedPenaltyAfter", "scoreBefore", "scoreAfter",
            "accepted", "reason");

    private static JsonNode samples;
    private static JsonNode candidates;
    private static JsonNode tagMapping;
    private static Map<String, Integer> penalty;
    private static Set<String> tripRules;
    private static Set<String> autoActions;
    private static List<String> hashKeys;
    private static int maxIterations;

    @BeforeAll
    static void loadData() throws IOException {
        JsonMapper mapper = JsonMapper.builder().build();
        samples = read(mapper, "repair_samples.json");
        candidates = read(mapper, "replacement_candidates.json");
        tagMapping = read(mapper, "tag_mapping.json");
        JsonNode meta = samples.path("_meta");
        penalty = new HashMap<>(DEF_PENALTY);
        for (Map.Entry<String, JsonNode> e : meta.path("penaltyTable").properties()) {
            penalty.put(e.getKey(), e.getValue().asInt());
        }
        tripRules = new HashSet<>();
        for (JsonNode r : meta.path("tripRules")) {
            tripRules.add(r.asString());
        }
        autoActions = new HashSet<>();
        for (JsonNode a : meta.path("autoExecutableActions")) {
            autoActions.add(a.asString());
        }
        hashKeys = new ArrayList<>();
        JsonNode hk = meta.path("rules").path("stateHashKeys");
        if (hk.isArray() && !hk.isEmpty()) {
            hk.forEach(n -> hashKeys.add(n.asString()));
        } else {
            hashKeys.addAll(DEF_HASH_KEYS);
        }
        maxIterations = meta.path("maxIterations").asInt(3);
    }

    private static JsonNode read(JsonMapper mapper, String name) throws IOException {
        // 优先 classpath（pom 的 copy-demo-data 把 data/*.json 复制到 demo/），退回仓库 data/ 目录
        try (InputStream in = B46ReplayTest.class.getClassLoader().getResourceAsStream("demo/" + name)) {
            if (in != null) {
                return mapper.readTree(in.readAllBytes());
            }
        }
        Path cwd = Path.of("").toAbsolutePath();
        Path file = cwd.resolve("data").resolve(name);
        if (!Files.isRegularFile(file)) {
            Path parent = cwd.getParent();
            if (parent != null) {
                file = parent.resolve("data").resolve(name);
            }
        }
        assertThat(Files.isRegularFile(file)).as("找不到数据文件 %s", name).isTrue();
        return mapper.readTree(Files.readAllBytes(file));
    }

    /** 由契约 findings 实算 failCount / cappedPenalty / weightedPenalty / score。 */
    private static Metrics metrics(JsonNode findings) {
        int fail = 0, weighted = 0, capped = 0;
        Map<String, Integer> counts = new HashMap<>();
        for (JsonNode fd : findings) {
            String rule = fd.path("ruleCode").asString("");
            String level = fd.path("level").asString("");
            if (!COUNTED.contains(level)) {
                continue;
            }
            JsonNode ref = fd.path("itemRef");
            int day = ref.isNull() ? 0 : ref.path("dayNo").asInt(0);
            int p = fd.has("penalty") ? fd.path("penalty").asInt() : penalty.getOrDefault(rule, 0);
            weighted += p;
            if (level.equals("FAIL")) {
                fail++;
            }
            String key = tripRules.contains(rule) ? rule + "|TRIP" : rule + "|" + day;
            int c = counts.getOrDefault(key, 0) + 1;
            counts.put(key, c);
            int cap = tripRules.contains(rule) ? 1 : 2;
            if (c <= cap) {
                capped += p;
            }
        }
        int score = Math.max(0, Math.min(100, (int) Math.floor(100 - capped + 0.5)));
        return new Metrics(fail, weighted, capped, score);
    }

    /** 规范 JSON：items 按 dayNo/orderNo 排序，键序取自 _meta.rules.stateHashKeys，无空格、UTF-8。 */
    private static String stateHash(JsonNode items) {
        List<JsonNode> ordered = new ArrayList<>();
        items.forEach(ordered::add);
        ordered.sort(Comparator
                .comparingInt((JsonNode n) -> n.path("dayNo").asInt())
                .thenComparingInt(n -> n.path("orderNo").asInt()));
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < ordered.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            JsonNode item = ordered.get(i);
            sb.append('{');
            for (int k = 0; k < hashKeys.size(); k++) {
                if (k > 0) {
                    sb.append(',');
                }
                String key = hashKeys.get(k);
                sb.append('"').append(key).append("\":");
                JsonNode v = item.get(key);
                if (v == null || v.isNull()) {
                    sb.append("null");
                } else if (v.isNumber()) {
                    sb.append(v.asInt());
                } else {
                    sb.append(quote(v.asString()));
                }
            }
            sb.append('}');
        }
        sb.append(']');
        return sha256(sb.toString());
    }

    private static String quote(String s) {
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.append('"').toString();
    }

    private static String sha256(String s) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) {
                sb.append(HEX[(b >> 4) & 0xF]).append(HEX[b & 0xF]);
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 字典序严格变小才接受：(failCount, weightedPenalty, −score)。 */
    private static boolean better(Metrics before, Metrics after) {
        if (after.fail != before.fail) {
            return after.fail < before.fail;
        }
        if (after.weighted != before.weighted) {
            return after.weighted < before.weighted;
        }
        return -after.score < -before.score;
    }

    /** 逐轮轨迹，字段与契约 RepairTraceEntry 对齐。 */
    private static final class Trace {
        int iteration;
        String actionCode;
        JsonNode targetItem;
        int failBefore, failAfter, wpBefore, wpAfter, scoreBefore, scoreAfter;
        boolean accepted;
        String reason;

        JsonNode toJson(JsonMapper mapper) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("iteration", iteration);
            m.put("actionCode", actionCode);
            m.put("targetItem", targetItem == null || targetItem.isNull() ? null : targetItem);
            m.put("failCountBefore", failBefore);
            m.put("failCountAfter", failAfter);
            m.put("weightedPenaltyBefore", wpBefore);
            m.put("weightedPenaltyAfter", wpAfter);
            m.put("scoreBefore", scoreBefore);
            m.put("scoreAfter", scoreAfter);
            m.put("accepted", accepted);
            m.put("reason", reason);
            return mapper.valueToTree(m);
        }
    }

    private record Result(String status, String reason, int iterations, int score,
                          Metrics baseline, List<Trace> trace) {
    }

    /** 按参考模型 replay 单个契约样本。 */
    private static Result replay(JsonNode sample) {
        JsonNode baseline = sample.path("baseline");
        JsonNode curItems = baseline.path("items");
        JsonNode curFindings = baseline.path("findings");
        Metrics cur = metrics(curFindings);
        Metrics base = new Metrics(cur.fail, cur.weighted, cur.capped, cur.score);
        Set<String> seen = new HashSet<>();
        seen.add(stateHash(curItems));
        String status = null, reason = null;
        int iterations = 0;
        List<Trace> trace = new ArrayList<>();

        for (JsonNode step : sample.path("iterations")) {
            iterations = step.path("iteration").asInt();
            String code = step.path("actionCode").asString("");
            JsonNode newItems = step.path("itemsAfter");
            JsonNode newFindings = step.path("findingsAfter");
            Metrics next = metrics(newFindings);

            Trace row = new Trace();
            row.iteration = iterations;
            row.actionCode = code;
            row.targetItem = step.path("targetItem");
            row.failBefore = cur.fail;
            row.failAfter = next.fail;
            row.wpBefore = cur.weighted;
            row.wpAfter = next.weighted;
            row.scoreBefore = cur.score;
            row.scoreAfter = next.score;

            // P0-2：非 MVP 动作只生成建议，不进入执行/接受/回滚
            if (!autoActions.contains(code)) {
                row.reason = "非 MVP 动作仅生成建议，不进入自动迭代";
                trace.add(row);
                continue;
            }
            String h = stateHash(newItems);
            if (seen.contains(h)) {
                status = "NOT_CONVERGED";
                reason = "REPEATED_STATE";
                row.reason = "重复 stateHash，回滚并停止";
                trace.add(row);
                break;
            }
            if (!better(cur, next)) {
                row.reason = "字典序未严格改善，回滚";
                trace.add(row);
                continue;
            }
            curItems = newItems;
            curFindings = newFindings;
            cur = next;
            seen.add(h);
            row.accepted = true;
            row.reason = code;
            trace.add(row);
            if (cur.fail == 0) {
                status = "CONVERGED";
                reason = "failCount=0";
                break;
            }
        }
        if (status == null) {
            if (cur.fail == 0) {
                status = "CONVERGED";
                reason = "failCount=0";
            } else {
                status = "NOT_CONVERGED";
                reason = "MAX_ITERATIONS";
            }
        }
        return new Result(status, reason, iterations, cur.score, base, trace);
    }

    @Test
    void allRepairSamplesReplayToExpected() {
        JsonMapper mapper = JsonMapper.builder().build();
        List<String> mismatches = new ArrayList<>();
        for (JsonNode sample : samples.path("samples")) {
            String id = sample.path("caseId").asString();
            Result got = replay(sample);
            JsonNode exp = sample.path("expected");
            if (!got.status.equals(exp.path("status").asString())) {
                mismatches.add(id + ": status expected=" + exp.path("status").asString()
                        + " actual=" + got.status);
            }
            if (exp.has("reason") && !got.reason.equals(exp.path("reason").asString())) {
                mismatches.add(id + ": reason expected=" + exp.path("reason").asString()
                        + " actual=" + got.reason);
            }
            if (exp.has("iterations") && got.iterations != exp.path("iterations").asInt()) {
                mismatches.add(id + ": iterations expected=" + exp.path("iterations").asInt()
                        + " actual=" + got.iterations);
            }
            if (exp.has("finalScore") && got.score != exp.path("finalScore").asInt()) {
                mismatches.add(id + ": finalScore expected=" + exp.path("finalScore").asInt()
                        + " actual=" + got.score);
            }
            JsonNode expBase = exp.path("baseline");
            if (!expBase.isMissingNode()
                    && (got.baseline.fail != expBase.path("failCount").asInt()
                    || got.baseline.weighted != expBase.path("weightedPenalty").asInt()
                    || got.baseline.capped != expBase.path("cappedPenalty").asInt()
                    || got.baseline.score != expBase.path("score").asInt())) {
                mismatches.add(id + ": baseline mismatch expected=" + expBase + " actual=" + got.baseline);
            }
            // P1-3：逐轮轨迹断言
            JsonNode expTrace = exp.path("trace");
            if (expTrace.size() != got.trace.size()) {
                mismatches.add(id + ": trace size expected=" + expTrace.size()
                        + " actual=" + got.trace.size());
            } else {
                for (int i = 0; i < got.trace.size(); i++) {
                    JsonNode actual = got.trace.get(i).toJson(mapper);
                    JsonNode expected = expTrace.get(i);
                    for (String key : TRACE_KEYS) {
                        JsonNode av = actual.get(key);
                        JsonNode ev = expected.get(key);
                        if (av == null || ev == null || !av.equals(ev)) {
                            mismatches.add(id + ": trace[" + i + "]." + key
                                    + " expected=" + ev + " actual=" + av);
                        }
                    }
                }
            }
        }
        assertThat(mismatches).as("B-4.6 契约样本回测与 expected 不一致").isEmpty();
    }

    @Test
    void tripRulesOnlyContainR41() {
        assertThat(tripRules).as("trip 级规则只能有 R4.1").containsExactly("R4.1");
    }

    @Test
    void stateHashKeysAreExplicit() {
        assertThat(hashKeys).as("stateHash 键序必须显式声明（P1-2）")
                .containsExactlyElementsOf(DEF_HASH_KEYS);
    }

    @Test
    void samplesUseContractStructure() {
        List<String> errs = new ArrayList<>();
        for (JsonNode sample : samples.path("samples")) {
            String id = sample.path("caseId").asString();
            JsonNode trip = sample.path("trip");
            if (!trip.path("days").isArray() || trip.path("days").isEmpty()
                    || trip.path("origin").isMissingNode()) {
                errs.add(id + ": trip 缺 days/origin");
            }
            List<JsonNode> groups = new ArrayList<>();
            groups.add(sample.path("baseline"));
            sample.path("iterations").forEach(groups::add);
            for (JsonNode g : groups) {
                for (JsonNode it : g.path("items")) {
                    for (String key : List.of("dayNo", "orderNo", "amapPoiId", "poiName",
                            "fixedBooking", "mustVisit")) {
                        if (it.path(key).isMissingNode()) {
                            errs.add(id + ": item 缺 " + key);
                        }
                    }
                }
                JsonNode flds = g.has("findingsAfter") ? g.path("findingsAfter") : g.path("findings");
                for (JsonNode f : flds) {
                    for (String key : List.of("itemRef", "ruleCode", "ruleVersion", "level",
                            "evidence", "penalty", "capped")) {
                        if (f.path(key).isMissingNode()) {
                            errs.add(id + ": finding 缺 " + key);
                        }
                    }
                }
            }
        }
        assertThat(errs).as("B-4.6 样本必须使用契约结构（P0-4）").isEmpty();
    }

    /** B-4.6 补修：tags 来源同 TagMapping（poiTags 优先→categoryTags→空）。 */
    private static List<String> expectedTags(String poiId, String cat) {
        JsonNode byPoi = tagMapping.path("poiTags").get(poiId);
        if (byPoi != null && byPoi.isArray() && !byPoi.isEmpty()) {
            List<String> out = new ArrayList<>();
            byPoi.forEach(n -> out.add(n.asString()));
            return out;
        }
        JsonNode byCat = tagMapping.path("categoryTags").get(cat);
        if (byCat != null && byCat.isArray() && !byCat.isEmpty()) {
            List<String> out = new ArrayList<>();
            byCat.forEach(n -> out.add(n.asString()));
            return out;
        }
        return List.of();
    }

    @Test
    void replacementCandidatesMeetConstraints() {
        List<String> errs = new ArrayList<>();
        JsonNode targets = candidates.path("targets");
        int count = candidates.path("_meta").path("total").path("targets").asInt();
        assertThat(targets.size()).as("target 数量与 _meta 不一致").isEqualTo(count);

        Set<String> demoIds = Set.of(
                "B00140B59N", "B0IUPDSJHU", "B0FFHOSSGH", "B00140WBI1",
                "B00140U6L3", "B00140USZS", "B0014014AD");

        for (JsonNode t : targets) {
            JsonNode tg = t.path("target");
            String name = tg.path("poiName").asString();
            JsonNode cands = t.path("candidates");
            if (cands.size() != 2) {
                errs.add(name + ": 候选数=" + cands.size() + " != 2");
            }
            for (JsonNode c : cands) {
                String cname = c.path("name").asString();
                if (c.path("poiKey").asString().isEmpty()) {
                    errs.add(cname + ": 缺 poiKey（P1-1）");
                }
                if (!c.path("openCoversWeekend").asBoolean()) {
                    errs.add(cname + ": 演示日未覆盖开放时段（P1-1）");
                }
                if (!c.path("categoryRuleKey").asString().equals(tg.path("categoryRuleKey").asString())) {
                    errs.add(name + "→" + cname + ": 类别不一致");
                }
                if (!c.path("city").asString().equals("广州")) {
                    errs.add(cname + ": 非广州同城");
                }
                if (c.path("lng").asDouble() == 0 || c.path("lat").asDouble() == 0) {
                    errs.add(cname + ": 缺坐标");
                }
                if (demoIds.contains(c.path("amapPoiId").asString())) {
                    errs.add(cname + ": 候选是演示行程内 POI");
                }
                if (!c.path("verify").path("r11").asString().equals("PASS")
                        || !c.path("verify").path("r12").asString().equals("PASS")) {
                    errs.add(cname + ": 验证口径非 PASS");
                }
                // B-4.6 补修：tags 必须字符串数组、按 tag_mapping 策略、非 fixed 非空
                JsonNode tags = c.path("tags");
                if (!tags.isArray()) {
                    errs.add(cname + ": tags 非字符串数组");
                } else {
                    for (JsonNode tag : tags) {
                        if (!tag.isString()) {
                            errs.add(cname + ": tags 含非字符串元素");
                        }
                    }
                    List<String> want = expectedTags(c.path("amapPoiId").asString(),
                            c.path("categoryRuleKey").asString());
                    List<String> actual = new ArrayList<>();
                    tags.forEach(n -> actual.add(n.asString()));
                    if (!actual.equals(want)) {
                        errs.add(cname + ": tags 与 tag_mapping 策略不一致（" + actual + " != " + want + "）");
                    }
                    if (t.path("eligibility").path("replaceable").asBoolean()
                            && tags.isEmpty()) {
                        errs.add(cname + ": 自动可替换候选 tags 不可为空");
                    }
                }
            }
            if (tg.path("fixedBooking").asBoolean()
                    && t.path("eligibility").path("replaceable").asBoolean()) {
                errs.add(name + ": fixedBooking 不应可自动替换");
            }
        }
        assertThat(errs).as("B-4.6 替换候选约束校验失败").isEmpty();
    }

    private record Metrics(int fail, int weighted, int capped, int score) {
    }
}
