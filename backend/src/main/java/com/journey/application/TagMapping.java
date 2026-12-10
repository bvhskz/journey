package com.journey.application;

import com.journey.domain.validation.model.PlanItem;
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
 * 偏好标签映射：B 的 2.6 {@code data/tag_mapping.json}（打包到 {@code classpath:demo/}）。
 *
 * <p><b>取用策略</b>（B 已与 A 确认）：
 * <ol>
 *   <li>{@code poiTags} 非空 → 用 poiTags（按 amapPoiId）</li>
 *   <li>否则按 {@code categoryRuleKey} 取 {@code categoryTags}</li>
 *   <li>两者皆空 → 空集（R4.1 记 N/A 或 WARN，由规则决定）</li>
 * </ol>
 *
 * <p>不依赖快照中的 {@code item.tags}——快照不透传该字段。
 */
public final class TagMapping {

    private static final Logger log = LoggerFactory.getLogger(TagMapping.class);

    static final String RESOURCE = "/demo/tag_mapping.json";

    private final Map<String, Set<String>> poiTags;
    private final Map<String, Set<String>> categoryTags;
    private final boolean available;

    private TagMapping(Map<String, Set<String>> poiTags,
                       Map<String, Set<String>> categoryTags,
                       boolean available) {
        this.poiTags = Map.copyOf(poiTags);
        this.categoryTags = Map.copyOf(categoryTags);
        this.available = available;
    }

    public static TagMapping empty() {
        return new TagMapping(Map.of(), Map.of(), false);
    }

    /** 从 classpath 加载；文件缺失或损坏时返回 {@link #empty()} 并记 WARN。 */
    public static TagMapping load(ObjectMapper objectMapper) {
        try (InputStream in = TagMapping.class.getResourceAsStream(RESOURCE)) {
            if (in == null) {
                log.warn("Tag mapping not found on classpath: {}", RESOURCE);
                return empty();
            }
            JsonNode root = objectMapper.readTree(in);
            Map<String, Set<String>> poi = readMap(root.get("poiTags"));
            Map<String, Set<String>> category = readMap(root.get("categoryTags"));
            log.info("Tag mapping loaded: {} poiTags, {} categoryTags", poi.size(), category.size());
            return new TagMapping(poi, category, true);
        } catch (IOException | JacksonException ex) {
            log.warn("Unable to load tag mapping {}", RESOURCE, ex);
            return empty();
        }
    }

    /** 供单测构造。 */
    static TagMapping of(Map<String, Set<String>> poiTags, Map<String, Set<String>> categoryTags) {
        return new TagMapping(poiTags, categoryTags, true);
    }

    /**
     * 取行程项的偏好标签。
     *
     * @param item            行程项
     * @param categoryRuleKey 该 POI 的类别键（可为 null）
     * @return 标签集合；无映射时为空集
     */
    public Set<String> tagsOf(PlanItem item, String categoryRuleKey) {
        if (item != null) {
            String amapId = item.amapPoiId();
            if (amapId != null && !amapId.isBlank()) {
                Set<String> byPoi = poiTags.get(amapId.trim());
                if (byPoi != null && !byPoi.isEmpty()) {
                    return byPoi;
                }
            }
        }
        if (categoryRuleKey != null && !categoryRuleKey.isBlank()) {
            Set<String> byCategory = categoryTags.get(categoryRuleKey);
            if (byCategory != null && !byCategory.isEmpty()) {
                return byCategory;
            }
        }
        return Set.of();
    }

    public boolean available() {
        return available;
    }

    private static Map<String, Set<String>> readMap(JsonNode node) {
        if (node == null || !node.isObject()) {
            return Map.of();
        }
        Map<String, Set<String>> result = new HashMap<>();
        for (var entry : node.properties()) {
            JsonNode value = entry.getValue();
            if (value == null || !value.isArray() || value.isEmpty()) {
                continue;
            }
            Set<String> tags = new LinkedHashSet<>();
            for (JsonNode tag : value) {
                String text = tag.asString(null);
                if (text != null && !text.isBlank()) {
                    tags.add(text.trim());
                }
            }
            if (!tags.isEmpty()) {
                result.put(entry.getKey(), Set.copyOf(tags));
            }
        }
        return result;
    }
}