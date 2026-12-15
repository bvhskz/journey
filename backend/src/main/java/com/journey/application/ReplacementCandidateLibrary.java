package com.journey.application;

import com.journey.domain.validation.model.PlanItem;
import com.journey.domain.validation.repair.RepairCandidate;
import com.journey.domain.validation.repair.RepairCandidateSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 替换候选库：读取 B-4.6 {@code data/replacement_candidates.json}
 * （打包到 {@code classpath:demo/}），按目标 POI 的 {@code amapPoiId} / 名称提供候选。
 *
 * <p>候选项的 {@code replaceable} 取自目标 eligibility；{@code preverified} 为
 * verify.r11/r12 均为 PASS。文件缺失或损坏时返回空库，不阻塞修正任务。
 */
@Component
public class ReplacementCandidateLibrary implements RepairCandidateSource {

    private static final Logger log = LoggerFactory.getLogger(ReplacementCandidateLibrary.class);

    static final String RESOURCE = "/demo/replacement_candidates.json";

    private final Map<String, List<RepairCandidate>> byPoiId;
    private final Map<String, List<RepairCandidate>> byName;
    private final boolean available;

    /**
     * Spring 注入用构造。
     *
     * <p>本类另有私有的全参构造（供 {@link #empty()} 使用），必须显式标注，
     * 否则容器找不到唯一的候选构造而报「No default constructor found」。
     */
    @org.springframework.beans.factory.annotation.Autowired
    public ReplacementCandidateLibrary(ObjectMapper objectMapper) {
        Loaded loaded = load(objectMapper);
        this.byPoiId = loaded.byPoiId();
        this.byName = loaded.byName();
        this.available = loaded.available();
    }

    private ReplacementCandidateLibrary(Map<String, List<RepairCandidate>> byPoiId,
                                        Map<String, List<RepairCandidate>> byName,
                                        boolean available) {
        this.byPoiId = byPoiId;
        this.byName = byName;
        this.available = available;
    }

    public static ReplacementCandidateLibrary empty() {
        return new ReplacementCandidateLibrary(Map.of(), Map.of(), false);
    }

    static Loaded load(ObjectMapper objectMapper) {
        try (InputStream in = ReplacementCandidateLibrary.class.getResourceAsStream(RESOURCE)) {
            if (in == null) {
                log.warn("Replacement candidates not found on classpath: {}", RESOURCE);
                return new Loaded(Map.of(), Map.of(), false);
            }
            JsonNode root = objectMapper.readTree(in);
            JsonNode targets = root == null ? null : root.get("targets");
            if (targets == null || !targets.isArray()) {
                log.warn("Replacement candidates has no targets array: {}", RESOURCE);
                return new Loaded(Map.of(), Map.of(), false);
            }
            Map<String, List<RepairCandidate>> byId = new HashMap<>();
            Map<String, List<RepairCandidate>> byName = new HashMap<>();
            int count = 0;
            for (JsonNode targetNode : targets) {
                JsonNode target = targetNode.get("target");
                JsonNode eligibility = targetNode.get("eligibility");
                if (target == null || !target.isObject()) {
                    continue;
                }
                boolean replaceable = eligibility != null
                        && eligibility.path("replaceable").asBoolean(false);
                List<RankedCandidate> ranked = new ArrayList<>();
                JsonNode candidateNodes = targetNode.get("candidates");
                if (candidateNodes != null && candidateNodes.isArray()) {
                    for (JsonNode candidate : candidateNodes) {
                        String amapPoiId = text(candidate, "amapPoiId");
                        String name = text(candidate, "name");
                        if ((amapPoiId == null || amapPoiId.isBlank())
                                && (name == null || name.isBlank())) {
                            continue;
                        }
                        JsonNode verify = candidate.get("verify");
                        boolean preverified = verify != null
                                && "PASS".equals(text(verify, "r11"))
                                && "PASS".equals(text(verify, "r12"));
                        Integer rank = intOrNull(candidate, "rank");
                        ranked.add(new RankedCandidate(
                                rank == null ? Integer.MAX_VALUE : rank,
                                new RepairCandidate(
                                        amapPoiId,
                                        name,
                                        text(candidate, "city"),
                                        text(candidate, "categoryRuleKey"),
                                        null,
                                        null,
                                        doubleOrNull(candidate, "lng"),
                                        doubleOrNull(candidate, "lat"),
                                        intOrNull(candidate, "durationMin"),
                                        text(candidate, "environment"),
                                        parseTags(candidate),
                                        replaceable,
                                        preverified)));
                        count++;
                    }
                }
                ranked.sort(java.util.Comparator.comparingInt(RankedCandidate::rank));
                List<RepairCandidate> candidates = ranked.stream()
                        .map(RankedCandidate::candidate)
                        .toList();
                if (candidates.isEmpty()) {
                    continue;
                }
                List<RepairCandidate> immutable = List.copyOf(candidates);
                String poiId = text(target, "poiId");
                String poiName = text(target, "poiName");
                if (poiId != null && !poiId.isBlank()) {
                    byId.put(poiId.trim(), immutable);
                }
                if (poiName != null && !poiName.isBlank()) {
                    byName.put(poiName.trim(), immutable);
                }
            }
            log.info("Replacement candidates loaded: {} targets, {} candidates",
                    byId.size(), count);
            return new Loaded(Map.copyOf(byId), Map.copyOf(byName), true);
        } catch (IOException | JacksonException ex) {
            log.warn("Unable to load replacement candidates {}", RESOURCE, ex);
            return new Loaded(Map.of(), Map.of(), false);
        }
    }

    @Override
    public List<RepairCandidate> candidatesFor(PlanItem item) {
        if (item == null) {
            return List.of();
        }
        String amapPoiId = item.amapPoiId() == null ? null : item.amapPoiId().trim();
        if (amapPoiId != null && !amapPoiId.isBlank()) {
            List<RepairCandidate> byId = byPoiId.get(amapPoiId);
            if (byId != null) {
                return byId;
            }
        }
        String poiName = item.poiName() == null ? null : item.poiName().trim();
        if (poiName != null && !poiName.isBlank()) {
            List<RepairCandidate> byN = byName.get(poiName);
            if (byN != null) {
                return byN;
            }
        }
        return List.of();
    }

    public boolean available() {
        return available;
    }

    /**
     * B-4.6 补修：读取候选的 {@code tags} 字符串数组（去空白）。
     * 缺失 / null / 非数组 / 空数组 → {@link List#of()}；元素非字符串或去空白后为空则跳过。
     */
    static List<String> parseTags(JsonNode candidate) {
        JsonNode node = candidate == null ? null : candidate.get("tags");
        if (node == null || !node.isArray() || node.isEmpty()) {
            return List.of();
        }
        List<String> tags = new ArrayList<>();
        for (JsonNode tag : node) {
            if (tag.isString()) {
                String text = tag.asString().trim();
                if (!text.isEmpty()) {
                    tags.add(text);
                }
            }
        }
        return tags.isEmpty() ? List.of() : List.copyOf(tags);
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        String text = value.asString(null);
        return text == null || text.isBlank() ? null : text.trim();
    }

    private static Double doubleOrNull(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asDouble();
    }

    private static Integer intOrNull(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asInt();
    }

    private record RankedCandidate(int rank, RepairCandidate candidate) {
    }

    record Loaded(Map<String, List<RepairCandidate>> byPoiId,
                  Map<String, List<RepairCandidate>> byName,
                  boolean available) {
    }
}
