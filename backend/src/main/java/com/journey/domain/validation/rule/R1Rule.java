package com.journey.domain.validation.rule;

import com.journey.domain.enums.FindingLevel;
import com.journey.domain.enums.RuleCode;
import com.journey.domain.enums.UnknownReason;
import com.journey.domain.map.PoiCandidate;
import com.journey.domain.validation.data.PoiLookup;
import com.journey.domain.validation.data.RuleDataProvider;
import com.journey.domain.validation.engine.EngineConfig;
import com.journey.domain.validation.model.DayPlan;
import com.journey.domain.validation.model.Finding;
import com.journey.domain.validation.model.ItemRef;
import com.journey.domain.validation.model.PlanItem;
import com.journey.domain.validation.model.TripInput;
import com.journey.domain.validation.util.NameUtil;
import com.journey.domain.validation.util.SimilarityMatcher;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * R1.1 POI 存在性与 R1.2 城市归属（阶段三联网规则）。
 *
 * <p>R1.1：对每项检索候选，按归一化名称计算 Jaro-Winkler 相似度，取 Top3 证据；
 * 最高相似度 &ge; 阈值（初始 0.6）判 pass，否则 fail（疑似虚构）。检索失败记 unknown，
 * 证据带 {@code unknownReason}（AMAP_TIMEOUT / AMAP_QUOTA / RATE_LIMITED）与 {@code attempts=3}。
 *
 * <p>R1.2：复用同一批候选的最高相似项，比较候选城市与行程目的地；不一致 warn。
 * R1.1 失败或未接入时仍可独立判定；检索失败时同步 unknown。
 *
 * <p>阶段二夹具的 {@link RuleDataProvider#poiLookupOf} 返回 unsupported，本规则不产出发现，
 * 保证历史场景零变化。
 */
public final class R1Rule {

    static final int PENALTY_R11_FAIL = 18;
    static final int PENALTY_R12_WARN = 5;
    static final int TOP_N = 3;
    static final int ATTEMPTS = 3;

    private final EngineConfig config;

    public R1Rule(EngineConfig config) {
        this.config = config == null ? EngineConfig.defaults() : config;
    }

    public List<Finding> validate(TripInput trip, RuleDataProvider data) {
        if (!config.ruleR11Enabled() && !config.ruleR12Enabled()) {
            return List.of();
        }
        if (trip == null || trip.days() == null || data == null) {
            return List.of();
        }
        List<Finding> findings = new ArrayList<>();
        for (DayPlan day : trip.days()) {
            if (day == null || day.items() == null) {
                continue;
            }
            List<PlanItem> items = new ArrayList<>(day.items());
            items.sort(Comparator.comparingInt(item ->
                    item.orderNo() == null ? Integer.MAX_VALUE : item.orderNo()));
            for (PlanItem item : items) {
                PoiLookup lookup = data.poiLookupOf(trip, item);
                if (lookup == null || !lookup.supported()) {
                    continue;
                }
                Ranked ranked = rank(item, lookup.candidates());
                if (config.ruleR11Enabled()) {
                    findings.add(r11(day, item, lookup, ranked, data));
                }
                if (config.ruleR12Enabled()) {
                    findings.add(r12(trip, day, item, lookup, ranked));
                }
            }
        }
        return findings;
    }

    // ------------------------------------------------------------ R1.1

    private Finding r11(DayPlan day, PlanItem item, PoiLookup lookup, Ranked ranked,
                        RuleDataProvider data) {
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("inputName", item.poiName());
        evidence.put("normalizedInput", NameUtil.normalize(item.poiName()));
        evidence.put("threshold", config.similarityThreshold());

        if (lookup.failed()) {
            addUnknown(evidence, lookup.failure());
            return finding(day, item, RuleCode.R1_1, FindingLevel.UNKNOWN, evidence,
                    quote(item.poiName()) + "检索失败（" + failureLabel(lookup.failure())
                            + "）：请稍后重试，或手动确认名称后重新校验", 0);
        }

        evidence.put("topCandidates", topCandidates(ranked, TOP_N));
        Scored best = ranked.best();
        double similarity = best == null ? 0.0 : best.similarity();
        evidence.put("similarity", round4(similarity));
        if (best != null && best.candidate().name() != null) {
            evidence.put("candidateName", best.candidate().name());
        }
        if (best != null && best.candidate().amapPoiId() != null) {
            evidence.put("amapPoiId", best.candidate().amapPoiId());
        }

        // 别名命中是「精确名称匹配」，不是「ID 相同」：虚构名 + 真实 ID 仍会走 JW 判 fail。
        String aliasPoiId = aliasMatchedPoiId(data, ranked, item);
        boolean aliasMatch = aliasPoiId != null;
        if (aliasMatch) {
            evidence.put("matchSource", "ALIAS");
            evidence.put("aliasMatch", true);
            String canonicalName = data.canonicalNameOf(aliasPoiId);
            if (canonicalName != null && !canonicalName.isBlank()) {
                evidence.put("canonicalName", canonicalName);
            }
        }

        boolean pass = aliasMatch
                || (best != null && similarity >= config.similarityThreshold());
        return finding(day, item, RuleCode.R1_1,
                pass ? FindingLevel.PASS : FindingLevel.FAIL,
                evidence,
                pass ? null : "疑似虚构 POI" + quote(item.poiName())
                        + "（最高相似度 " + round3(similarity) + "，阈值 "
                        + config.similarityThreshold()
                        + "）：请核实名称、补充别名或替换为真实地点",
                pass ? 0 : PENALTY_R11_FAIL);
    }

    // ------------------------------------------------------------ R1.2

    private Finding r12(TripInput trip, DayPlan day, PlanItem item,
                        PoiLookup lookup, Ranked ranked) {
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("inputName", item.poiName());

        if (lookup.failed()) {
            addUnknown(evidence, lookup.failure());
            return finding(day, item, RuleCode.R1_2, FindingLevel.UNKNOWN, evidence,
                    quote(item.poiName()) + "检索失败（" + failureLabel(lookup.failure())
                            + "）：城市归属暂无法判定，请稍后重试", 0);
        }

        Scored best = ranked.best();
        if (best == null) {
            evidence.put("reason", "NO_CANDIDATE");
            return finding(day, item, RuleCode.R1_2, FindingLevel.UNKNOWN, evidence,
                    "未检索到" + quote(item.poiName()) + "的候选 POI：请确认名称无误或手动补充城市信息",
                    0);
        }

        String candidateCity = cityOf(best.candidate());
        String tripCity = trip.destinationCity();
        evidence.put("candidateCity", candidateCity);
        evidence.put("tripCity", tripCity);
        evidence.put("similarity", round4(best.similarity()));

        if (candidateCity == null || candidateCity.isBlank()) {
            evidence.put("reason", "MISSING_CANDIDATE_CITY");
            return finding(day, item, RuleCode.R1_2, FindingLevel.UNKNOWN, evidence,
                    "候选 POI" + quote(best.candidate().name())
                            + "缺少城市信息：请人工确认所属城市后重新校验", 0);
        }
        if (tripCity == null || tripCity.isBlank()) {
            evidence.put("reason", "MISSING_DESTINATION");
            return finding(day, item, RuleCode.R1_2, FindingLevel.UNKNOWN, evidence,
                    "行程未填写目的地城市：请补充目的地后重新校验", 0);
        }

        boolean same = cityEquals(candidateCity, tripCity);
        return finding(day, item, RuleCode.R1_2,
                same ? FindingLevel.PASS : FindingLevel.WARN,
                evidence,
                same ? null : "候选 POI" + quote(best.candidate().name()) + "位于" + candidateCity
                        + "，与行程目的地" + tripCity + "不一致：请确认是否正确或替换为"
                        + tripCity + "的同类地点",
                same ? 0 : PENALTY_R12_WARN);
    }

    // ------------------------------------------------------------ 候选排序 / 证据

    private Ranked rank(PlanItem item, List<PoiCandidate> candidates) {
        List<Scored> scored = new ArrayList<>();
        if (candidates != null) {
            for (PoiCandidate candidate : candidates) {
                if (candidate == null) {
                    continue;
                }
                scored.add(new Scored(candidate,
                        SimilarityMatcher.similarity(item.poiName(), candidate.name())));
            }
        }
        scored.sort(Comparator.comparingDouble(Scored::similarity).reversed()
                .thenComparing(scoredItem -> nullSafe(scoredItem.candidate().amapPoiId()))
                .thenComparing(scoredItem -> nullSafe(scoredItem.candidate().name())));
        return new Ranked(scored);
    }

    private static List<Map<String, Object>> topCandidates(Ranked ranked, int limit) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (int i = 0; i < ranked.scored().size() && i < limit; i++) {
            Scored scored = ranked.scored().get(i);
            Map<String, Object> node = new LinkedHashMap<>();
            node.put("name", scored.candidate().name());
            node.put("normalizedName", NameUtil.normalize(scored.candidate().name()));
            node.put("amapPoiId", scored.candidate().amapPoiId());
            String city = cityOf(scored.candidate());
            if (city != null) {
                node.put("cityName", city);
            }
            node.put("similarity", round4(scored.similarity()));
            result.add(node);
        }
        return result;
    }

    /**
     * 规范化后的精确别名匹配：输入名等于任一候选所属 POI 的 canonicalName/alias。
     *
     * <p>只按「名称 + 该候选的 amapPoiId」匹配；<b>不得</b>因为输入项与候选 ID 相同就通过，
     * 否则虚构名 + 真实 ID（L12）会被误判。
     *
     * @return 命中的候选 amapPoiId；未命中返回 null
     */
    private static String aliasMatchedPoiId(RuleDataProvider data, Ranked ranked, PlanItem item) {
        String input = NameUtil.normalize(item.poiName());
        if (input.isEmpty()) {
            return null;
        }
        for (Scored scored : ranked.scored()) {
            String amapId = scored.candidate().amapPoiId();
            if (amapId == null || amapId.isBlank()) {
                continue;
            }
            for (String alias : data.aliasesOf(amapId)) {
                if (input.equals(NameUtil.normalize(alias))) {
                    return amapId;
                }
            }
        }
        return null;
    }

    // ------------------------------------------------------------ 工具

    private Finding finding(DayPlan day, PlanItem item, RuleCode ruleCode, FindingLevel level,
                            Map<String, Object> evidence, String suggestion, int penalty) {
        return new Finding(
                new ItemRef(day.dayNo(), item.orderNo()),
                ruleCode,
                config.ruleVersion(),
                level,
                evidence,
                suggestion,
                penalty,
                false,
                null);
    }

    private static void addUnknown(Map<String, Object> evidence, UnknownReason reason) {
        if (reason != null) {
            evidence.put("unknownReason", reason.name());
            evidence.put("attempts", ATTEMPTS);
        } else {
            evidence.put("reason", "SEARCH_FAILED");
        }
    }

    /** 候选城市：cityName 优先，空时退 provinceName（直辖市常只给 pname）。 */
    private static String cityOf(PoiCandidate candidate) {
        if (candidate == null) {
            return null;
        }
        String city = candidate.cityName();
        if (city == null || city.isBlank()) {
            city = candidate.provinceName();
        }
        return city == null || city.isBlank() ? null : city.trim();
    }

    /** 城市比较：去空白、去尾缀「市」后比较；「广州」与「广州市」视为一致。 */
    static boolean cityEquals(String left, String right) {
        return canonicalCity(left).equals(canonicalCity(right));
    }

    private static String canonicalCity(String city) {
        if (city == null) {
            return "";
        }
        String value = city.replaceAll("\\s+", "").trim();
        if (value.endsWith("市")) {
            value = value.substring(0, value.length() - 1);
        }
        return value;
    }

    private static String nullSafe(String value) {
        return value == null ? "" : value;
    }

    private static double round4(double value) {
        return Math.round(value * 10_000.0) / 10_000.0;
    }

    private static double round3(double value) {
        return Math.round(value * 1_000.0) / 1_000.0;
    }

    private static String quote(String name) {
        return name == null || name.isBlank() ? "该 POI" : "「" + name.trim() + "」";
    }

    private static String failureLabel(UnknownReason reason) {
        if (reason == null) {
            return "原因未知";
        }
        return switch (reason) {
            case AMAP_TIMEOUT -> "高德接口超时";
            case AMAP_QUOTA -> "高德配额用尽";
            case RATE_LIMITED -> "触发限流";
        };
    }

    private record Scored(PoiCandidate candidate, double similarity) {
    }

    private record Ranked(List<Scored> scored) {

        Scored best() {
            return scored.isEmpty() ? null : scored.get(0);
        }
    }
}
