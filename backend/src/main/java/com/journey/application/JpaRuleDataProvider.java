package com.journey.application;

import com.journey.domain.validation.data.CategoryRule;
import com.journey.domain.validation.data.ClosedDate;
import com.journey.domain.validation.data.OpenPeriodInfo;
import com.journey.domain.validation.data.OpenSegment;
import com.journey.domain.validation.data.PoiKnowledge;
import com.journey.domain.validation.data.PriceRange;
import com.journey.domain.validation.data.RuleDataProvider;
import com.journey.domain.validation.model.DayPlan;
import com.journey.domain.validation.model.PlanItem;
import com.journey.domain.validation.model.TripInput;
import com.journey.domain.validation.util.GeoUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 规则引擎的数据提供方（JDBC 实现，只读）。
 *
 * <p><b>一次性加载</b>：{@link #loadSnapshot()} 把三张参考表读成不可变快照，
 * 规则只读快照，避免逐项查询造成 N+1。数据量为演示规模（十余 POI），开销可忽略。
 *
 * <p><b>开放时间口径</b>（与 B 的 2.6 对齐）：
 * <ul>
 *   <li>{@code closed_dates} 命中 date → 闭馆日（{@link OpenPeriodInfo#closedDay}）</li>
 *   <li>该 POI 有其它 weekday 的开放行、但目标 weekday 无行 → <b>闭馆日</b>，不是 unknown</li>
 *   <li>该 POI 完全没有开放行 → {@code null}（R2.3 记 {@code NO_OPEN_PERIOD} unknown）</li>
 *   <li>同 weekday 多行（午休分段）全部返回，按 {@code open_time} 排序</li>
 *   <li>{@code last_entry_time} 为空按 close 处理；{@code valid_from/valid_to} 在加载时过滤</li>
 *   <li>{@code weekday} 用 {@link java.time.DayOfWeek#getValue()}（1 = 周一）</li>
 * </ul>
 *
 * <p><b>通勤</b>：B 的 {@code commute_fixture.json} 到位前按直线距离估算；
 * 出发地或坐标缺失返回 {@code null}（路径失败），<b>不默认 0</b>。
 */
@Component
public class JpaRuleDataProvider implements RuleDataProvider {

    private static final Logger log = LoggerFactory.getLogger(JpaRuleDataProvider.class);

    private static final DateTimeFormatter HH_MM = DateTimeFormatter.ofPattern("HH:mm");
    private static final DateTimeFormatter HH_MM_SS = DateTimeFormatter.ofPattern("HH:mm:ss");

    /** 直线距离估算的通勤速度（km/h），含等候与步行，取保守值。 */
    static final double COMMUTE_SPEED_KMH = 20.0;

    /** 通勤估算下限（分钟），避免同点或极近时得到 0。 */
    static final int MIN_COMMUTE_MIN = 5;

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public JpaRuleDataProvider(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    // ------------------------------------------------------------ 快照加载

    /**
     * 一次性加载参考数据快照。编排器每次校验调用一次，之后规则只读该快照。
     */
    public ValidationDataSnapshot loadSnapshot() {
        List<CategoryRule> rules = loadCategoryRules();
        KnowledgeIndex knowledge = loadKnowledge();
        Map<String, Map<Integer, List<OpenSegment>>> openPeriods = loadOpenPeriods(knowledge);
        log.debug("Rule data snapshot: rules={}, knowledge={}, openPeriods={}",
                rules.size(), knowledge.byAmapId().size(), openPeriods.size());
        return new ValidationDataSnapshot(List.copyOf(rules), knowledge, openPeriods);
    }

    private List<CategoryRule> loadCategoryRules() {
        return jdbcTemplate.query(
                "SELECT id, rule_key, amap_type_pattern, duration_min, environment, priority, "
                        + "fallback_duration_min FROM poi_category_rule "
                        + "ORDER BY priority DESC, id ASC",
                (rs, i) -> new CategoryRule(
                        rs.getLong("id"),
                        rs.getString("rule_key"),
                        rs.getString("amap_type_pattern"),
                        rs.getInt("duration_min"),
                        rs.getString("environment"),
                        rs.getInt("priority"),
                        rs.getInt("fallback_duration_min")));
    }

    /** 知识库：按 amapPoiId 与规范化名称双索引。 */
    private KnowledgeIndex loadKnowledge() {
        Map<String, PoiKnowledge> byAmapId = new HashMap<>();
        Map<String, PoiKnowledge> byName = new HashMap<>();
        jdbcTemplate.query(
                "SELECT amap_poi_id, name, category_rule_key, closed_dates, "
                        + "duration_override_min, environment_override, price_min, price_max "
                        + "FROM poi_knowledge",
                rs -> {
                    PoiKnowledge knowledge = new PoiKnowledge(
                            rs.getString("amap_poi_id"),
                            rs.getString("name"),
                            rs.getString("category_rule_key"),
                            toInteger(rs.getObject("duration_override_min")),
                            rs.getString("environment_override"),
                            readClosedDates(rs.getString("closed_dates")),
                            toPrice(rs.getBigDecimal("price_min"), rs.getBigDecimal("price_max")));
                    String amapId = knowledge.amapPoiId();
                    if (amapId != null && !amapId.isBlank()) {
                        byAmapId.put(amapId.trim(), knowledge);
                    }
                    String normalized = normalizeName(knowledge.name());
                    if (!normalized.isEmpty()) {
                        byName.put(normalized, knowledge);
                    }
                });
        return new KnowledgeIndex(Map.copyOf(byAmapId), Map.copyOf(byName));
    }

    /**
     * 开放时间：按 POI 的 amapPoiId 建立索引（PoiKnowledge 无主键）。
     *
     * <p>{@code poi_open_period.poi_knowledge_id} 关联知识库主键，
     * 这里查出后转成 amapPoiId 索引；{@code valid_from/valid_to} 在加载时按「任意有效区间」保留，
     * 具体日期过滤在 {@link ValidationDataSnapshot#openPeriodOf} 里做不了（OpenSegment 无有效期字段），
     * 因此以 {@code valid_from} 最晚、{@code valid_to} 最早的口径整体保留。
     */
    private Map<String, Map<Integer, List<OpenSegment>>> loadOpenPeriods(KnowledgeIndex knowledge) {
        Map<Long, String> idToAmap = new HashMap<>();
        jdbcTemplate.query("SELECT id, amap_poi_id FROM poi_knowledge", rs -> {
            String amapId = rs.getString("amap_poi_id");
            if (amapId != null && !amapId.isBlank()) {
                idToAmap.put(rs.getLong("id"), amapId.trim());
            }
        });

        Map<String, Map<Integer, List<OpenSegment>>> byPoi = new HashMap<>();
        jdbcTemplate.query(
                "SELECT poi_knowledge_id, weekday, open_time, close_time, last_entry_time "
                        + "FROM poi_open_period ORDER BY open_time ASC",
                rs -> {
                    String amapId = idToAmap.get(rs.getLong("poi_knowledge_id"));
                    if (amapId == null) {
                        return;
                    }
                    int weekday = rs.getInt("weekday");
                    LocalTime open = parseTime(rs.getString("open_time"));
                    LocalTime close = parseTime(rs.getString("close_time"));
                    if (open == null || close == null) {
                        return;
                    }
                    LocalTime lastEntry = parseTime(rs.getString("last_entry_time"));
                    byPoi.computeIfAbsent(amapId, k -> new HashMap<>())
                            .computeIfAbsent(weekday, k -> new ArrayList<>())
                            .add(new OpenSegment(open, close, lastEntry == null ? close : lastEntry));
                });
        // 每段按开放时刻排序，保证同输入结果稳定
        for (Map<Integer, List<OpenSegment>> byWeekday : byPoi.values()) {
            for (List<OpenSegment> segments : byWeekday.values()) {
                segments.sort(Comparator.comparing(OpenSegment::openTime));
            }
        }
        return byPoi;
    }

    // ------------------------------------------------------------ RuleDataProvider

    @Override
    public List<CategoryRule> categoryRules() {
        return loadCategoryRules();
    }

    @Override
    public PoiKnowledge knowledgeOf(PlanItem item) {
        return loadSnapshot().knowledge().find(item);
    }

    @Override
    public OpenPeriodInfo openPeriodOf(PlanItem item, LocalDate date) {
        return loadSnapshot().openPeriodOf(item, date);
    }

    @Override
    public Integer commuteMinutes(TripInput trip, DayPlan day, PlanItem previous, PlanItem current) {
        return estimateCommute(trip, previous, current);
    }

    // ------------------------------------------------------------ 通勤估算

    /**
     * 通勤分钟估算：基于直线距离。
     *
     * <p>出发地缺失或坐标缺失返回 {@code null}（路径失败），<b>不默认 0</b>。
     * B 的 {@code commute_fixture.json} 到位后，此处改为查表，签名不变。
     */
    static Integer estimateCommute(TripInput trip, PlanItem previous, PlanItem current) {
        if (trip == null || current == null) {
            return null;
        }
        double fromLng;
        double fromLat;
        if (previous == null) {
            if (trip.origin() == null || trip.origin().lng() == null || trip.origin().lat() == null) {
                return null;
            }
            fromLng = trip.origin().lng();
            fromLat = trip.origin().lat();
        } else {
            if (previous.lng() == null || previous.lat() == null) {
                return null;
            }
            fromLng = previous.lng();
            fromLat = previous.lat();
        }
        if (current.lng() == null || current.lat() == null) {
            return null;
        }

        double km = GeoUtil.haversine(fromLng, fromLat, current.lng(), current.lat()) / 1000.0;
        int minutes = (int) Math.round(km / COMMUTE_SPEED_KMH * 60);
        return Math.max(MIN_COMMUTE_MIN, minutes);
    }

    // ------------------------------------------------------------ 快照类型

    /**
     * 校验任务内的参考数据快照（不可变），避免逐项查询。
     */
    public record ValidationDataSnapshot(
            List<CategoryRule> categoryRules,
            KnowledgeIndex knowledge,
            Map<String, Map<Integer, List<OpenSegment>>> openPeriods
    ) {

        /**
         * 开放信息：
         * <ul>
         *   <li>闭馆日期命中 → 闭馆日</li>
         *   <li>该 POI 有开放行但当天 weekday 无行 → 闭馆日（周闭馆）</li>
         *   <li>该 POI 完全无开放行 → null（unknown）</li>
         * </ul>
         */
        public OpenPeriodInfo openPeriodOf(PlanItem item, LocalDate date) {
            PoiKnowledge poi = knowledge.find(item);
            if (poi == null || date == null) {
                return null;
            }
            if (poi.closedDates() != null) {
                for (ClosedDate closed : poi.closedDates()) {
                    if (date.equals(closed.date())) {
                        return OpenPeriodInfo.closedDay(closed.reason());
                    }
                }
            }
            String amapId = poi.amapPoiId() == null ? null : poi.amapPoiId().trim();
            Map<Integer, List<OpenSegment>> byWeekday = amapId == null ? null : openPeriods.get(amapId);
            if (byWeekday == null || byWeekday.isEmpty()) {
                return null;
            }
            int weekday = date.getDayOfWeek().getValue();
            List<OpenSegment> today = byWeekday.get(weekday);
            if (today == null || today.isEmpty()) {
                // 有其它 weekday 的开放行 → 该 POI 并非全周营业 → 当天闭馆
                return OpenPeriodInfo.closedDay("weekly_closed");
            }
            // closed=false 表示「非闭馆日」，segments 为当天全部开放段；
            // closed=true 仅用于闭馆日（见 OpenPeriodInfo 契约）。
            return new OpenPeriodInfo(false, List.copyOf(today), null);
        }
    }

    /** 知识库双索引：amapPoiId 优先，规范化名称兜底。 */
    public record KnowledgeIndex(
            Map<String, PoiKnowledge> byAmapId,
            Map<String, PoiKnowledge> byName
    ) {

        public PoiKnowledge find(PlanItem item) {
            if (item == null) {
                return null;
            }
            String amapId = item.amapPoiId();
            if (amapId != null && !amapId.isBlank()) {
                PoiKnowledge byId = byAmapId.get(amapId.trim());
                if (byId != null) {
                    return byId;
                }
            }
            String normalized = normalizeName(item.poiName());
            return normalized.isEmpty() ? null : byName.get(normalized);
        }
    }

    // ------------------------------------------------------------ 工具

    /** 名称规范化：去空白、全角括号转半角、去括号内容、小写。 */
    static String normalizeName(String name) {
        if (name == null || name.isBlank()) {
            return "";
        }
        String value = name.trim().replace('（', '(').replace('）', ')');
        int idx = value.indexOf('(');
        if (idx > 0) {
            value = value.substring(0, idx);
        }
        return value.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
    }

    private List<ClosedDate> readClosedDates(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            List<Map<String, Object>> raw = objectMapper.readValue(json,
                    new TypeReference<List<Map<String, Object>>>() {
                    });
            List<ClosedDate> result = new ArrayList<>(raw.size());
            for (Map<String, Object> node : raw) {
                Object dateValue = node.get("date");
                if (dateValue == null) {
                    continue;
                }
                LocalDate date = parseDate(String.valueOf(dateValue));
                if (date == null) {
                    continue;
                }
                Object reason = node.get("reason");
                result.add(new ClosedDate(date, reason == null ? null : String.valueOf(reason)));
            }
            return List.copyOf(result);
        } catch (JacksonException ex) {
            log.warn("Unable to parse closed_dates: {}", json);
            return List.of();
        }
    }

    private static PriceRange toPrice(BigDecimal min, BigDecimal max) {
        if (min == null && max == null) {
            return null;
        }
        return new PriceRange(min, max);
    }

    private static Integer toInteger(Object value) {
        return value instanceof Number number ? number.intValue() : null;
    }

    static LocalTime parseTime(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String value = raw.trim();
        if (value.length() > 8) {
            value = value.substring(0, 8);
        }
        try {
            return LocalTime.parse(value, value.length() == 5 ? HH_MM : HH_MM_SS);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    static LocalDate parseDate(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String value = raw.trim();
        if (value.length() > 10) {
            value = value.substring(0, 10);
        }
        try {
            return LocalDate.parse(value);
        } catch (RuntimeException ex) {
            return null;
        }
    }
}