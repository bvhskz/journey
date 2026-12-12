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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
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
import java.util.Map;
import java.util.Set;

/**
 * 规则引擎的数据提供方（JDBC 实现，只读）。
 *
 * <p><b>一次性快照（2.7 评审修复）</b>：规则引擎<b>必须</b>通过
 * {@link ValidationDataSnapshot#asProvider()} 拿只读快照，这样一次 validate 内不触发任何 SQL；
 * 本类自身的 {@code knowledgeOf} / {@code openPeriodOf} 每次调用都会全量重查，仅用于非规则场景。
 *
 * <p><b>数据来源</b>：
 * <ul>
 *   <li>{@code poi_category_rule} / {@code poi_knowledge} / {@code poi_open_period}：数据库</li>
 *   <li>通勤：{@link CommuteFixture}（B 的 2.6 {@code commute_fixture.json}）</li>
 *   <li>偏好标签：{@link TagMapping}（B 的 2.6 {@code tag_mapping.json}）</li>
 * </ul>
 *
 * <p><b>开放时间四态</b>：
 * <ol>
 *   <li>{@code closed_dates} 命中 date → 闭馆日</li>
 *   <li>有其它 weekday 行但目标 weekday 无行 → <b>周闭馆</b>（不是 unknown）</li>
 *   <li>完全无开放行 → {@code null}（R2.3 记 {@code NO_OPEN_PERIOD} unknown）</li>
 *   <li>同 weekday 多行（午休分段）→ 全部返回、按 {@code open_time} 排序</li>
 * </ol>
 */
@Component
public class JpaRuleDataProvider implements RuleDataProvider, RuleDataSnapshotSource {

    private static final Logger log = LoggerFactory.getLogger(JpaRuleDataProvider.class);

    private static final DateTimeFormatter HH_MM = DateTimeFormatter.ofPattern("HH:mm");
    private static final DateTimeFormatter HH_MM_SS = DateTimeFormatter.ofPattern("HH:mm:ss");

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final CommuteFixture commuteFixture;
    private final TagMapping tagMapping;
    private final AliasMapping aliasMapping;

    @Autowired
    public JpaRuleDataProvider(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this(jdbcTemplate, objectMapper,
                CommuteFixture.load(objectMapper), TagMapping.load(objectMapper),
                AliasMapping.load(objectMapper));
    }

    /** 供单测注入固定 fixture / 映射。 */
    JpaRuleDataProvider(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper,
                        CommuteFixture commuteFixture, TagMapping tagMapping) {
        this(jdbcTemplate, objectMapper, commuteFixture, tagMapping, AliasMapping.empty());
    }

    /** 供单测注入固定 fixture / 映射（含别名表）。 */
    JpaRuleDataProvider(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper,
                        CommuteFixture commuteFixture, TagMapping tagMapping,
                        AliasMapping aliasMapping) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.commuteFixture = commuteFixture;
        this.tagMapping = tagMapping;
        this.aliasMapping = aliasMapping;
    }

    // ------------------------------------------------------------ 快照

    /**
     * 一次性加载全部参考数据。<b>每次 validate 调用一次</b>，
     * 之后规则只读 {@link ValidationDataSnapshot#asProvider()}。
     */
    @Override
    public RuleDataProvider snapshotProvider() {
        return loadSnapshot().asProvider();
    }

    /** 加载完整快照（含通勤 fixture 与标签映射）。 */
    public ValidationDataSnapshot loadSnapshot() {
        List<CategoryRule> rules = loadCategoryRules();
        KnowledgeIndex knowledge = loadKnowledge();
        Map<String, Map<Integer, List<OpenPeriodRow>>> openPeriods = loadOpenPeriods();
        log.debug("Rule data snapshot: rules={}, knowledge={}, openPeriods={}",
                rules.size(), knowledge.byAmapId().size(), openPeriods.size());
        return new ValidationDataSnapshot(
                List.copyOf(rules), knowledge, openPeriods, commuteFixture, tagMapping, aliasMapping);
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
                    String normalized = PoiKeys.normalizeName(knowledge.name());
                    if (!normalized.isEmpty()) {
                        byName.put(normalized, knowledge);
                    }
                });
        return new KnowledgeIndex(Map.copyOf(byAmapId), Map.copyOf(byName));
    }

    /**
     * 开放时间：按 POI 的 amapPoiId 索引（{@code PoiKnowledge} 无主键）。
     *
     * <p>{@code valid_from/valid_to} 在此处过滤：只保留与「至少一段时间有效」的行，
     * 具体日期的判定在 {@link ValidationDataSnapshot#openPeriodOf} 里按 date 复核。
     */
    private Map<String, Map<Integer, List<OpenPeriodRow>>> loadOpenPeriods() {
        Map<Long, String> idToAmap = new HashMap<>();
        jdbcTemplate.query("SELECT id, amap_poi_id FROM poi_knowledge", rs -> {
            String amapId = rs.getString("amap_poi_id");
            if (amapId != null && !amapId.isBlank()) {
                idToAmap.put(rs.getLong("id"), amapId.trim());
            }
        });

        Map<String, Map<Integer, List<OpenPeriodRow>>> byPoi = new HashMap<>();
        jdbcTemplate.query(
                "SELECT poi_knowledge_id, weekday, open_time, close_time, last_entry_time, "
                        + "valid_from, valid_to FROM poi_open_period ORDER BY open_time ASC",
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
                    // 阶段三：有效期参与过滤，供淡旺季数据使用
                    byPoi.computeIfAbsent(amapId, k -> new HashMap<>())
                            .computeIfAbsent(weekday, k -> new ArrayList<>())
                            .add(new OpenPeriodRow(open, close,
                                    lastEntry == null ? close : lastEntry,
                                    parseDate(rs.getString("valid_from")),
                                    parseDate(rs.getString("valid_to"))));
                });
        // 每段按开放时刻排序，保证同输入结果稳定
        for (Map<Integer, List<OpenPeriodRow>> byWeekday : byPoi.values()) {
            for (List<OpenPeriodRow> rows : byWeekday.values()) {
                rows.sort(Comparator.comparing(OpenPeriodRow::openTime));
            }
        }
        return byPoi;
    }

    // ------------------------------------------------------------ RuleDataProvider（单条口径）

    @Override
    public List<CategoryRule> categoryRules() {
        return loadSnapshot().categoryRules();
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
        return commuteFixture.minutes(trip, previous, current);
    }

    @Override
    public Set<String> tagsOf(PlanItem item) {
        PoiKnowledge knowledge = loadSnapshot().knowledge().find(item);
        return tagMapping.tagsOf(item, knowledge == null ? null : knowledge.categoryRuleKey());
    }

    @Override
    public Set<String> aliasesOf(String amapPoiId) {
        return aliasMapping.aliasesOf(amapPoiId);
    }

    @Override
    public String canonicalNameOf(String amapPoiId) {
        return aliasMapping.canonicalNameOf(amapPoiId);
    }

    @Override
    public PriceRange priceOf(PlanItem item) {
        PoiKnowledge knowledge = loadSnapshot().knowledge().find(item);
        return knowledge == null ? null : knowledge.price();
    }

    // ------------------------------------------------------------ 快照类型

    /**
     * 校验任务内的参考数据快照（不可变）。
     *
     * <p>{@link #asProvider()} 返回只读快照的 {@link RuleDataProvider}，
     * 规则引擎用它，<b>一次 validate 内不产生任何 SQL</b>。
     */
    public record ValidationDataSnapshot(
            List<CategoryRule> categoryRules,
            KnowledgeIndex knowledge,
            Map<String, Map<Integer, List<OpenPeriodRow>>> openPeriods,
            CommuteFixture commute,
            TagMapping tags,
            AliasMapping aliases
    ) {

        /** 只读快照的 RuleDataProvider：不做任何数据库访问。 */
        public RuleDataProvider asProvider() {
            return new SnapshotProvider(this);
        }

        /**
         * 开放信息四态：闭馆日期 → 周闭馆 → null（unknown）→ 正常开放段。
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
            Map<Integer, List<OpenPeriodRow>> byWeekday = amapId == null ? null : openPeriods.get(amapId);
            if (byWeekday == null || byWeekday.isEmpty()) {
                return null;
            }
            int weekday = date.getDayOfWeek().getValue();
            List<OpenPeriodRow> today = byWeekday.get(weekday);
            if (today == null || today.isEmpty()) {
                // 有其它 weekday 的开放行 → 该 POI 并非全周营业 → 当天闭馆
                return OpenPeriodInfo.closedDay("weekly_closed");
            }
            // 阶段三：按 valid_from/valid_to 过滤出当天有效的时段
            List<OpenSegment> valid = new ArrayList<>(today.size());
            for (OpenPeriodRow row : today) {
                if (row.validOn(date)) {
                    valid.add(row.toSegment());
                }
            }
            if (valid.isEmpty()) {
                // 该 weekday 有行但都不在有效期内 → 数据不足，按 unknown 处理
                return null;
            }
            // closed=false 表示「非闭馆日」；closed=true 仅用于闭馆日
            return new OpenPeriodInfo(false, List.copyOf(valid), null);
        }
    }

    /** 只读快照的 RuleDataProvider 实现。 */
    private static final class SnapshotProvider implements RuleDataProvider {

        private final ValidationDataSnapshot snapshot;

        SnapshotProvider(ValidationDataSnapshot snapshot) {
            this.snapshot = snapshot;
        }

        @Override
        public List<CategoryRule> categoryRules() {
            return snapshot.categoryRules();
        }

        @Override
        public PoiKnowledge knowledgeOf(PlanItem item) {
            return snapshot.knowledge().find(item);
        }

        @Override
        public OpenPeriodInfo openPeriodOf(PlanItem item, LocalDate date) {
            return snapshot.openPeriodOf(item, date);
        }

        @Override
        public Integer commuteMinutes(TripInput trip, DayPlan day,
                                      PlanItem previous, PlanItem current) {
            return snapshot.commute().minutes(trip, previous, current);
        }

        @Override
        public Set<String> tagsOf(PlanItem item) {
            PoiKnowledge knowledge = snapshot.knowledge().find(item);
            return snapshot.tags().tagsOf(item,
                    knowledge == null ? null : knowledge.categoryRuleKey());
        }

        @Override
        public Set<String> aliasesOf(String amapPoiId) {
            return snapshot.aliases().aliasesOf(amapPoiId);
        }

        @Override
        public String canonicalNameOf(String amapPoiId) {
            return snapshot.aliases().canonicalNameOf(amapPoiId);
        }

        @Override
        public PriceRange priceOf(PlanItem item) {
            PoiKnowledge knowledge = snapshot.knowledge().find(item);
            return knowledge == null ? null : knowledge.price();
        }
    }

    /**
     * 一条开放时段：内部保留有效期，对外转为 {@link OpenSegment}。
     *
     * <p>2.5 的 {@code OpenSegment} 无日期字段，因此有效期过滤必须在这里完成，
     * 否则淡旺季数据会被错误合并。
     */
    public record OpenPeriodRow(
            LocalTime openTime,
            LocalTime closeTime,
            LocalTime lastEntryTime,
            LocalDate validFrom,
            LocalDate validTo
    ) {

        /** 该时段在指定日期是否有效：无 validFrom 视为起始无限，无 validTo 视为一直有效。 */
        public boolean validOn(LocalDate date) {
            if (date == null) {
                return true;
            }
            if (validFrom != null && date.isBefore(validFrom)) {
                return false;
            }
            return validTo == null || !date.isAfter(validTo);
        }

        public OpenSegment toSegment() {
            return new OpenSegment(openTime, closeTime, lastEntryTime);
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
            String normalized = PoiKeys.normalizeName(item.poiName());
            return normalized.isEmpty() ? null : byName.get(normalized);
        }
    }

    // ------------------------------------------------------------ 工具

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
        return min == null && max == null ? null : new PriceRange(min, max);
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