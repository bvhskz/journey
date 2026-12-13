package com.journey.application;

import com.journey.api.dto.PreferencesParseResultDto;
import com.journey.api.error.BizException;
import com.journey.api.error.ErrorCode;
import com.journey.domain.llm.LlmService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 自然语言偏好解析（{@code POST /api/trips/{id}/preferences/parse}）。
 *
 * <p><b>降级优先于报错</b>：LLM 不可用 / 超时 / 输出不合法，一律返回
 * {@code degraded=true} + 空结果 + HTTP 200，<b>绝不返回 5xx</b>。
 *
 * <p><b>输出强过滤</b>（任务书 §1）：
 * <ul>
 *   <li>{@code pace} 只能是 EASY / STANDARD / COMPACT，否则置 null</li>
 *   <li>预算 0–5000 且 {@code budgetMin ≤ budgetMax}，否则丢弃该字段</li>
 *   <li>{@code tags} ≤5 个、每个 ≤32 字，超出的丢弃</li>
 * </ul>
 */
@Service
public class PreferenceParseService {

    private static final Logger log = LoggerFactory.getLogger(PreferenceParseService.class);

    static final Set<String> PACES = Set.of("EASY", "STANDARD", "COMPACT");
    static final int BUDGET_MIN = 0;
    static final int BUDGET_MAX = 5000;
    static final int MAX_TAGS = 5;
    static final int MAX_TAG_LENGTH = 32;

    private static final String PROMPT_TEMPLATE = """
            从下面这段中文旅游偏好描述中提取结构化字段，只输出 JSON，不要任何解释。

            描述：
            %s

            输出格式（必须是合法 JSON）：
            {"pace": "EASY|STANDARD|COMPACT", "budgetMin": 整数, "budgetMax": 整数, "tags": ["标签"]}

            规则：
            - pace：语气轻松/悠闲 → EASY；正常 → STANDARD；紧凑/赶 → COMPACT；无法判断则省略该字段
            - budgetMin / budgetMax：人均每日预算（元，0–5000 的整数）；"人均200左右" 可给 150 和 250；无法判断则省略
            - tags：偏好标签，最多 5 个，每个不超过 10 个字，如「博物馆」「历史街区」「美食」；无偏好给空数组
            - 无法提取的字段直接省略，不要编造
            """;

    private final LlmService llmService;
    private final TripAppService tripAppService;
    private final ObjectMapper objectMapper;

    public PreferenceParseService(LlmService llmService,
                                  TripAppService tripAppService,
                                  ObjectMapper objectMapper) {
        this.llmService = llmService;
        this.tripAppService = tripAppService;
        this.objectMapper = objectMapper;
    }

    /**
<<<<<<< HEAD
     * 解析偏好。
=======
     * 解析偏好（trip 级旧端点）。
>>>>>>> origin/main
     *
     * @param text 自然语言描述
     * @return 解析结果；任何异常路径都返回 degraded
     */
    public PreferencesParseResultDto parse(Long tripId, String text) {
        // v3 契约声明 404：行程不存在时报错，不能静默返回 200
        if (tripId == null || tripAppService.get(tripId, false) == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "行程不存在");
        }
<<<<<<< HEAD
=======
        return parse(text);
    }

    /**
     * 无 tripId 解析入口（契约 v3.1 {@code POST /api/preferences/parse}）。
     *
     * <p>解析本身不依赖 trip 数据，跳过行程存在性校验；LLM 调用、强过滤与
     * degraded 逻辑与旧入口完全一致。
     */
    public PreferencesParseResultDto parse(String text) {
>>>>>>> origin/main
        if (text == null || text.isBlank()) {
            return PreferencesParseResultDto.ofEmpty();
        }
        if (!llmService.available()) {
            log.info("Preference parse degraded: LLM not configured");
            return PreferencesParseResultDto.ofDegraded();
        }

        LlmService.LlmResult result = llmService.completeJson(
                String.format(PROMPT_TEMPLATE, text), 0.1);

        if (result.degraded()) {
            log.warn("Preference parse degraded: {}", result.reason());
            return PreferencesParseResultDto.ofDegraded();
        }

        JsonNode root;
        try {
            root = objectMapper.readTree(result.json());
        } catch (JacksonException ex) {
            log.warn("Preference parse degraded: LLM_BAD_OUTPUT (not JSON)");
            return PreferencesParseResultDto.ofDegraded();
        }
        if (root == null || !root.isObject()) {
            log.warn("Preference parse degraded: LLM_BAD_OUTPUT (not object)");
            return PreferencesParseResultDto.ofDegraded();
        }

        String pace = sanitizePace(text(root, "pace"));
        Integer budgetMin = sanitizeBudget(intOrNull(root, "budgetMin"));
        Integer budgetMax = sanitizeBudget(intOrNull(root, "budgetMax"));
        // min ≤ max 校验：不满足则两个都丢
        if (budgetMin != null && budgetMax != null && budgetMin > budgetMax) {
            log.debug("Preference parse: budgetMin({}) > budgetMax({}), dropped both",
                    budgetMin, budgetMax);
            budgetMin = null;
            budgetMax = null;
        }
        List<String> tags = sanitizeTags(root.get("tags"));

        return new PreferencesParseResultDto(pace, budgetMin, budgetMax, tags, false);
    }

    // ------------------------------------------------------------ 过滤

    static String sanitizePace(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim().toUpperCase(java.util.Locale.ROOT);
        return PACES.contains(value) ? value : null;
    }

    static Integer sanitizeBudget(Integer raw) {
        if (raw == null || raw < BUDGET_MIN || raw > BUDGET_MAX) {
            return null;
        }
        return raw;
    }

    static List<String> sanitizeTags(JsonNode node) {
        if (node == null || !node.isArray()) {
            return List.of();
        }
        Set<String> unique = new LinkedHashSet<>();
        for (JsonNode tag : node) {
            String value = tag == null || tag.isNull() ? null : tag.asString(null);
            if (value == null) {
                continue;
            }
            String trimmed = value.trim();
            if (trimmed.isEmpty() || trimmed.length() > MAX_TAG_LENGTH) {
                continue;
            }
            unique.add(trimmed);
            if (unique.size() >= MAX_TAGS) {
                break;
            }
        }
        return List.copyOf(new ArrayList<>(unique));
    }

    private static String text(JsonNode node, String field) {
        JsonNode v = node.get(field);
        return v == null || v.isNull() ? null : v.asString(null);
    }

    private static Integer intOrNull(JsonNode node, String field) {
        JsonNode v = node.get(field);
        if (v == null || v.isNull()) {
            return null;
        }
        if (v.isNumber()) {
            return v.asInt();
        }
        // 容忍模型返回 "200" 这种字符串数字
        try {
            return Integer.parseInt(v.asString("").trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }
}