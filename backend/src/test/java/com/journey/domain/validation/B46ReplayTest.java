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
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * B-4.6 样本回测：以与 {@code data/phase4_backtest.py} 一致的参考模型 replay
 * {@code data/repair_samples.json}，断言四个样本的收敛/护栏口径；并校验
 * {@code data/replacement_candidates.json} 的候选结构约束。
 *
 * <p>参考模型来自详设 §3 口径基线表 + §8 算法判定 + A-4.1 契约 v4：
 * <ul>
 *   <li>cappedPenalty：同规则同日≤2、trip 级≤1、仅 WARN/FAIL 计分；</li>
 *   <li>score=round(clamp(100−Σcapped,0,100))；weightedPenalty=Σ WARN/FAIL penalty（不封顶）；</li>
 *   <li>接受字典序：(failCount, weightedPenalty, −score) 严格变小才接受，否则回滚；</li>
 *   <li>stateHash=sha256(规范 JSON(items 按 dayNo/orderNo 排序，键序固定、无空格、UTF-8))，命中历史即回滚停止；</li>
 *   <li>&gt;3 轮仍 fail → NOT_CONVERGED(MAX_ITERATIONS)。</li>
 * </ul>
 * 本测试无数据库、无网络、无 Key，进 CI；与 Python 脚本互为交叉验证。
 */
class B46ReplayTest {

    private static final List<String> ITEM_KEYS =
            List.of("dayNo", "orderNo", "poiId", "requestedStartTime", "transportMode");
    private static final Set<String> COUNTED = Set.of("WARN", "FAIL");
    private static final String[] HEX = "0123456789abcdef".split("");

    private static JsonNode samples;
    private static JsonNode candidates;
    private static Map<String, Integer> penalty;
    private static Set<String> tripRules;
    private static int maxIterations;

    @BeforeAll
    static void loadData() throws IOException {
        JsonMapper mapper = JsonMapper.builder().build();
        samples = read(mapper, "repair_samples.json");
        candidates = read(mapper, "replacement_candidates.json");
        JsonNode meta = samples.path("_meta");
        penalty = new HashMap<>();
        for (Map.Entry<String, JsonNode> e : meta.path("penaltyTable").properties()) {
            penalty.put(e.getKey(), e.getValue().asInt());
        }
        tripRules = new HashSet<>();
        for (JsonNode r : meta.path("tripRules")) {
            tripRules.add(r.asString());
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

    /** 由 findings 实算 failCount / cappedPenalty / weightedPenalty / score。 */
    private static Metrics metrics(JsonNode findings) {
        int fail = 0, weighted = 0, capped = 0;
        Map<String, Integer> counts = new HashMap<>();
        for (JsonNode fd : findings) {
            String rule = fd.path("ruleCode").asString("");
            String level = fd.path("level").asString("");
            int day = fd.path("dayNo").asInt(0);
            if (!COUNTED.contains(level)) {
                continue;
            }
            int p = penalty.getOrDefault(rule, 0);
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

    /** 规范 JSON：items 按 dayNo/orderNo 排序，每项键序固定、无空格、UTF-8，再 sha256。 */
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
            for (int k = 0; k < ITEM_KEYS.size(); k++) {
                if (k > 0) {
                    sb.append(',');
                }
                String key = ITEM_KEYS.get(k);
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

    private record Result(String status, String reason, int iterations, int maxScore) {
    }

    /** 按参考模型 replay 单个样本。 */
    private static Result replay(JsonNode sample) {
        JsonNode baseline = sample.path("baseline");
        JsonNode curItems = baseline.path("items");
        JsonNode curFindings = baseline.path("findings");
        Metrics cur = metrics(curFindings);
        Set<String> seen = new HashSet<>();
        seen.add(stateHash(curItems));
        String status = null, reason = null;
        int iterations = 0, maxScore = cur.score;

        for (JsonNode step : sample.path("iterations")) {
            iterations = step.path("iteration").asInt();
            JsonNode newItems = step.path("itemsAfter");
            JsonNode newFindings = step.path("findingsAfter");
            Metrics next = metrics(newFindings);
            String h = stateHash(newItems);
            maxScore = Math.max(maxScore, next.score);

            if (seen.contains(h)) {
                status = "NOT_CONVERGED";
                reason = "REPEATED_STATE";
                break;
            }
            if (!better(cur, next)) {
                continue; // 回滚：状态/findings 不变，不加入 seen
            }
            curItems = newItems;
            curFindings = newFindings;
            cur = next;
            seen.add(h);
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
        return new Result(status, reason, iterations, maxScore);
    }

    @Test
    void allRepairSamplesReplayToExpected() {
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
            if (exp.has("finalScore") && got.maxScore != exp.path("finalScore").asInt()) {
                mismatches.add(id + ": finalScore expected=" + exp.path("finalScore").asInt()
                        + " actual=" + got.maxScore);
            }
        }
        assertThat(mismatches).as("B-4.6 样本回测与 expected 不一致").isEmpty();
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
            }
            if (tg.path("fixedBooking").asBoolean()
                    && t.path("eligibility").path("replaceable").asBoolean()) {
                errs.add(name + ": fixedBooking 不应可自动替换");
            }
        }
        assertThat(errs).as("B-4.6 替换候选约束校验失败").isEmpty();
    }

    @Test
    void pythonAndJavaStateHashAgreeOnCanonicalForm() {
        // 规范 JSON 的键序/无空格约定：以 Python json.dumps(separators=(',',':')) 的输出为准。
        // 这里显式断言首项基线状态哈希，防止两侧实现漂移。
        JsonNode baseline = samples.path("samples").get(0).path("baseline").path("items");
        String h = stateHash(baseline);
        assertThat(h).as("stateHash 必须是 64 位 sha256 十六进制").matches("[0-9a-f]{64}");
        // REPAIR-01 baseline 与 Python phase4_backtest.py 的 a505d444 一致
        assertThat(h).startsWith("a505d444");
    }

    private record Metrics(int fail, int weighted, int capped, int score) {
    }
}
