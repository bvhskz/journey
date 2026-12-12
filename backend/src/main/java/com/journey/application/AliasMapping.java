package com.journey.application;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * POI 别名映射（B 的 3.5 数据包 {@code data/alias_mapping.json}，打包到 {@code classpath:demo/}）。
 *
 * <p>用途：高德 detail 返回的规范名与用户输入差异过大时（如「陈家祠」→「广东民间工艺博物馆」），
 * 仅靠 Jaro-Winkler 会低于 0.6 误判虚构。R1.1 在相似度判定前做一次
 * <b>按 amapPoiId 限定的规范化精确匹配</b>：输入名等于该 ID 的 canonicalName 或任一 alias
 * 即视为命中。
 *
 * <p><b>禁止只看 amapPoiId 就判 PASS</b>：虚构名 + 真实 ID（标注样本 L12）必须保持 FAIL，
 * 因此本类只回答「名称是否命中」，不回答「ID 是否存在」。
 *
 * <p>文件格式（B 提供）：
 * <pre>
 * {"mappings":[
 *   {"amapPoiId":"B00140B59N","canonicalName":"广东民间工艺博物馆",
 *    "aliases":["陈家祠","陈氏书院"],"source":"...","checkedAt":"2026-12-13"}
 * ]}
 * </pre>
 * 兼容顶层数组写法。文件缺失或损坏时返回 {@link #empty()}，不阻塞整单。
 */
public final class AliasMapping {

    private static final Logger log = LoggerFactory.getLogger(AliasMapping.class);

    static final String RESOURCE = "/demo/alias_mapping.json";

    private final Map<String, AliasEntry> entriesByPoiId;
    private final boolean available;

    private AliasMapping(Map<String, AliasEntry> entriesByPoiId, boolean available) {
        this.entriesByPoiId = Map.copyOf(entriesByPoiId);
        this.available = available;
    }

    public static AliasMapping empty() {
        return new AliasMapping(Map.of(), false);
    }

    /** 从 classpath 加载；文件缺失或损坏时返回 {@link #empty()} 并记 WARN。 */
    public static AliasMapping load(ObjectMapper objectMapper) {
        try (InputStream in = AliasMapping.class.getResourceAsStream(RESOURCE)) {
            if (in == null) {
                log.warn("Alias mapping not found on classpath: {}", RESOURCE);
                return empty();
            }
            JsonNode root = objectMapper.readTree(in);
            JsonNode mappings = root != null && root.isArray()
                    ? root : root == null ? null : root.get("mappings");
            if (mappings == null || !mappings.isArray()) {
                log.warn("Alias mapping has no mappings array: {}", RESOURCE);
                return empty();
            }
            Map<String, AliasEntry> byPoi = new HashMap<>();
            for (JsonNode node : mappings) {
                String amapId = text(node, "amapPoiId");
                if (amapId == null) {
                    continue;
                }
                String canonicalName = text(node, "canonicalName");
                Set<String> names = new LinkedHashSet<>();
                addName(names, canonicalName);
                JsonNode aliases = node.get("aliases");
                if (aliases != null && aliases.isArray()) {
                    for (JsonNode alias : aliases) {
                        addName(names, alias.asString(null));
                    }
                }
                if (!names.isEmpty()) {
                    byPoi.put(amapId, new AliasEntry(canonicalName, Set.copyOf(names)));
                }
            }
            log.info("Alias mapping loaded: {} POIs", byPoi.size());
            return new AliasMapping(byPoi, true);
        } catch (IOException | JacksonException ex) {
            log.warn("Unable to load alias mapping {}", RESOURCE, ex);
            return empty();
        }
    }

    /** 供单测构造（无 canonicalName）。 */
    static AliasMapping of(Map<String, Set<String>> namesByPoiId) {
        Map<String, AliasEntry> entries = new HashMap<>();
        namesByPoiId.forEach((key, value) ->
                entries.put(key, new AliasEntry(null, Set.copyOf(value))));
        return new AliasMapping(entries, true);
    }

    /** 供单测构造。 */
    static AliasMapping of(String amapPoiId, String canonicalName, Set<String> names) {
        return new AliasMapping(
                Map.of(amapPoiId, new AliasEntry(canonicalName, Set.copyOf(names))), true);
    }

    /**
     * 某个 POI 的规范名与别名（原始文本，由规则层做 NameUtil 归一化后精确比较）。
     *
     * @return 名称集合（canonicalName + aliases）；无映射返回空集
     */
    public Set<String> aliasesOf(String amapPoiId) {
        AliasEntry entry = entryOf(amapPoiId);
        return entry == null ? Set.of() : entry.names();
    }

    /** 高德 detail 返回的规范名，仅用于证据展示；无映射返回 null。 */
    public String canonicalNameOf(String amapPoiId) {
        AliasEntry entry = entryOf(amapPoiId);
        return entry == null ? null : entry.canonicalName();
    }

    public boolean available() {
        return available;
    }

    private AliasEntry entryOf(String amapPoiId) {
        if (amapPoiId == null || amapPoiId.isBlank()) {
            return null;
        }
        return entriesByPoiId.get(amapPoiId.trim());
    }

    private static void addName(Set<String> target, String value) {
        if (value != null && !value.isBlank()) {
            target.add(value.trim());
        }
    }

    private static String text(JsonNode node, String field) {
        if (node == null || node.isNull()) {
            return null;
        }
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asString(null);
    }

    private record AliasEntry(String canonicalName, Set<String> names) {
    }
}
