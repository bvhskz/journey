package com.journey.application;

import com.journey.api.error.BizException;
import com.journey.api.error.ErrorCode;
import com.journey.domain.validation.model.DayPlan;
import com.journey.domain.validation.model.Origin;
import com.journey.domain.validation.model.PlanItem;
import com.journey.domain.validation.model.TripInput;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;

/**
 * 输入快照解析器：{@code validation_run.input_snapshot} 的 JSON → 领域 {@link TripInput}。
 *
 * <p>快照由 {@code ValidationJobService#buildInputSnapshot} 生成，结构固定。解析口径：
 * <ul>
 *   <li>{@code dayStartTime} / {@code requestedStartTime} 兼容 {@code HH:mm} 与 {@code HH:mm:ss}</li>
 *   <li>{@code origin} 为空、{@code tags} 为空、{@code durationMin} / {@code environment} 缺失
 *       均不抛异常——降级为 null 或空列表，由规则引擎按 unknown / N/A 处理</li>
 *   <li>快照本身损坏（非 JSON、缺 {@code days}）才抛 50001</li>
 * </ul>
 *
 * <p>解析器是纯函数、无状态，可在异步线程安全调用。
 */
@Component
public class SnapshotTripInputParser {

    private static final Logger log = LoggerFactory.getLogger(SnapshotTripInputParser.class);

    private static final DateTimeFormatter HH_MM = DateTimeFormatter.ofPattern("HH:mm");
    private static final DateTimeFormatter HH_MM_SS = DateTimeFormatter.ofPattern("HH:mm:ss");

    private final ObjectMapper objectMapper;

    public SnapshotTripInputParser(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /**
     * 解析输入快照。快照结构损坏时抛 {@link BizException}（50001）。
     */
    public TripInput parse(String snapshot) {
        if (snapshot == null || snapshot.isBlank()) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, "输入快照为空");
        }
        JsonNode root;
        try {
            root = objectMapper.readTree(snapshot);
        } catch (JacksonException ex) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, "输入快照不是合法 JSON");
        }
        if (root == null || !root.isObject()) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, "输入快照不是 JSON 对象");
        }

        return new TripInput(
                root.path("tripId").asLong(0L),
                firstText(root, "destination", "destinationCity"),
                textOrNull(root, "pace"),
                intOrNull(root, "budgetMin"),
                intOrNull(root, "budgetMax"),
                stringList(root.get("tags")),
                origin(root.get("origin")),
                textOrNull(root, "transportMode"),
                dayList(root.get("days")));
    }

    // ------------------------------------------------------------ 各层解析

    private List<DayPlan> dayList(JsonNode days) {
        if (days == null || !days.isArray() || days.isEmpty()) {
            return List.of();
        }
        List<DayPlan> result = new ArrayList<>(days.size());
        for (JsonNode day : days) {
            result.add(new DayPlan(
                    intOrNull(day, "dayNo"),
                    date(day.path("date").asString(null)),
                    time(day.path("dayStartTime").asString(null)),
                    itemList(day.get("items"))));
        }
        return result;
    }

    private List<PlanItem> itemList(JsonNode items) {
        if (items == null || !items.isArray() || items.isEmpty()) {
            return List.of();
        }
        List<PlanItem> result = new ArrayList<>(items.size());
        for (JsonNode item : items) {
            result.add(new PlanItem(
                    longOrNull(item, "itemId"),
                    intOrNull(item, "orderNo"),
                    textOrNull(item, "amapPoiId"),
                    textOrNull(item, "poiName"),
                    doubleOrNull(item, "lng"),
                    doubleOrNull(item, "lat"),
                    // 快照只带 categoryRuleId；类别键由 JpaRuleDataProvider 的知识库补齐
                    null,
                    textOrNull(item, "poiType"),
                    textOrNull(item, "poiTypecode"),
                    intOrNull(item, "durationMin"),
                    textOrNull(item, "durationSource"),
                    textOrNull(item, "environment"),
                    time(item.path("requestedStartTime").asString(null)),
                    intOrNull(item, "declaredCommuteMin"),
                    intOrNull(item, "bufferMin"),
                    textOrNull(item, "transportMode"),
                    boolOrNull(item, "fixedBooking"),
                    boolOrNull(item, "mustVisit"),
                    List.of()));
        }
        return result;
    }

    /** 出发地：{@code {"name":..,"lng":..,"lat":..}}，缺失或全空返回 null。 */
    private Origin origin(JsonNode node) {
        if (node == null || !node.isObject()) {
            return null;
        }
        String name = textOrNull(node, "name");
        Double lng = doubleOrNull(node, "lng");
        Double lat = doubleOrNull(node, "lat");
        if (name == null && lng == null && lat == null) {
            return null;
        }
        return new Origin(name, lng, lat);
    }

    private List<String> stringList(JsonNode node) {
        if (node == null || !node.isArray() || node.isEmpty()) {
            return List.of();
        }
        List<String> result = new ArrayList<>(node.size());
        for (JsonNode n : node) {
            String text = n.asString(null);
            if (text != null && !text.isBlank()) {
                result.add(text.trim());
            }
        }
        return result;
    }

    /** 依次读取第一个非空文本字段；用于兼容 {@code destination} / {@code destinationCity}。 */
    private static String firstText(JsonNode root, String... keys) {
        for (String key : keys) {
            String value = textOrNull(root, key);
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    // ------------------------------------------------------------ 类型转换（容错）

    /** 解析 {@code HH:mm} 或 {@code HH:mm:ss}；空值或非法值返回 null。 */
    private static LocalTime time(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String value = raw.trim();
        try {
            return LocalTime.parse(value, value.length() == 5 ? HH_MM : HH_MM_SS);
        } catch (DateTimeParseException ex) {
            log.warn("Unable to parse time '{}', treated as null", raw);
            return null;
        }
    }

    /** 解析 ISO 日期；空值或非法值返回 null。 */
    private static LocalDate date(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(raw.trim());
        } catch (DateTimeParseException ex) {
            log.warn("Unable to parse date '{}', treated as null", raw);
            return null;
        }
    }

    private static String textOrNull(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        String text = value.asString(null);
        return text == null || text.isBlank() ? null : text.trim();
    }

    private static Integer intOrNull(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asInt();
    }

    private static Long longOrNull(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asLong();
    }

    private static Double doubleOrNull(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asDouble();
    }

    private static Boolean boolOrNull(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asBoolean();
    }
}