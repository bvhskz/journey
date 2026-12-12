package com.journey.application;

import com.journey.domain.validation.data.CategoryRule;
import com.journey.domain.validation.data.OpenPeriodInfo;
import com.journey.domain.validation.data.OpenSegment;
import com.journey.domain.validation.data.PoiKnowledge;
import com.journey.domain.validation.model.DayPlan;
import com.journey.domain.validation.model.Origin;
import com.journey.domain.validation.model.PlanItem;
import com.journey.domain.validation.model.TripInput;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.RowMapper;
import tools.jackson.databind.ObjectMapper;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

/**
 * {@link JpaRuleDataProvider} 单元测试：mock {@link JdbcTemplate}，覆盖任务书 §2 的口径。
 *
 * <p>核心是开放时间的四态判定：
 * <ol>
 *   <li>闭馆日期命中 → 闭馆日</li>
 *   <li>有其它 weekday 行但目标 weekday 无行 → <b>周闭馆</b>（不是 unknown）</li>
 *   <li>完全无开放行 → {@code null}（unknown）</li>
 *   <li>同 weekday 多行（午休分段）→ 全部返回、按 open_time 排序</li>
 * </ol>
 *
 * <p>另有通勤估算与名称规范化的单元口径。
 */
class JpaRuleDataProviderTest {

    private static final LocalDate MONDAY = LocalDate.of(2026, 12, 28);     // weekday=1
    private static final LocalDate TUESDAY = LocalDate.of(2026, 12, 29);    // weekday=2

    private JdbcTemplate jdbc;
    private JpaRuleDataProvider provider;

    @BeforeEach
    void setUp() {
        jdbc = mock(JdbcTemplate.class);
        provider = new JpaRuleDataProvider(jdbc, new ObjectMapper(),
                CommuteFixture.empty(), TagMapping.empty());
    }

    // ---------------------------------------------------------------- 辅助

    private static PlanItem item(String amapId, String name) {
        return new PlanItem(null, 1, amapId, name, 113.245, 23.127,
                null, null, null, 60, "poi_category_rule@v1", "INDOOR",
                LocalTime.of(9, 0), null, 10, "TRANSIT",
                false, false, List.of());
    }

    private static TripInput tripWithOrigin(Double lng, Double lat) {
        return new TripInput(1L, "广州", "STANDARD", 100, 300, List.of(),
                new Origin("广州南站", lng, lat), "TRANSIT", List.of());
    }

    // ---------------------------------------------------------------- 名称规范化

    @Test
    void normalizesNameByStrippingWhitespaceAndBrackets() {
        assertThat(PoiKeys.normalizeName("  陈家祠 ")).isEqualTo("陈家祠");
        assertThat(PoiKeys.normalizeName("广州博物馆（镇海楼展区）"))
                .isEqualTo("广州博物馆");
        assertThat(PoiKeys.normalizeName("广州博物馆(镇海楼展区)"))
                .isEqualTo("广州博物馆");
        assertThat(PoiKeys.normalizeName(null)).isEmpty();
        assertThat(PoiKeys.normalizeName("  ")).isEmpty();
    }

    // ---------------------------------------------------------------- 时间解析

    @Test
    void parsesBothTimeFormats() {
        assertThat(JpaRuleDataProvider.parseTime("09:00")).isEqualTo(LocalTime.of(9, 0));
        assertThat(JpaRuleDataProvider.parseTime("17:30:00")).isEqualTo(LocalTime.of(17, 30));
        assertThat(JpaRuleDataProvider.parseTime(null)).isNull();
        assertThat(JpaRuleDataProvider.parseTime("bad")).isNull();
    }

    @Test
    void parsesDatesWithOptionalTimeSuffix() {
        assertThat(JpaRuleDataProvider.parseDate("2026-12-28")).isEqualTo(MONDAY);
        assertThat(JpaRuleDataProvider.parseDate("2026-12-28 00:00:00")).isEqualTo(MONDAY);
        assertThat(JpaRuleDataProvider.parseDate(null)).isNull();
    }

    // ---------------------------------------------------------------- 通勤估算

    @Test
    void commuteIsNullWhenOriginHasNoCoordinates() {
        TripInput trip = tripWithOrigin(null, null);
        assertThat(CommuteFixture.empty().minutes(trip, null, item("B1", "A"))).isNull();
    }

    @Test
    void commuteIsNullWhenOriginMissing() {
        TripInput trip = new TripInput(1L, "广州", "STANDARD", 100, 300, List.of(), null, "TRANSIT", List.of());
        assertThat(CommuteFixture.empty().minutes(trip, null, item("B1", "A"))).isNull();
    }

    @Test
    void commuteIsNullWhenCurrentHasNoCoordinates() {
        TripInput trip = tripWithOrigin(113.269, 23.005);
        PlanItem noCoord = new PlanItem(null, 1, null, "无坐标", null, null,
                null, null, null, 60, null, null, null, null, 10, null, false, false, List.of());
        assertThat(CommuteFixture.empty().minutes(trip, null, noCoord)).isNull();
    }

    @Test
    void commuteIsEstimatedFromStraightLine() {
        TripInput trip = tripWithOrigin(113.269, 23.005);
        PlanItem chenjiaci = item("B00140B59N", "陈家祠");   // 约 14 km

        Integer minutes = CommuteFixture.empty().minutes(trip, null, chenjiaci);

        assertThat(minutes).isNotNull().isGreaterThan(CommuteFixture.FALLBACK_MIN);
        // 约 14km / 25km/h ≈ 34 分钟，给足容差
        assertThat(minutes).isBetween(20, 60);
    }

    @Test
    void commuteHasMinimumFloor() {
        TripInput trip = tripWithOrigin(113.245448, 23.12715);
        PlanItem same = item("B00140B59N", "陈家祠");   // 与出发地几乎同点

        // 禁止默认 0：即使距离为 0 也取下限
        assertThat(CommuteFixture.empty().minutes(trip, null, same))
                .isEqualTo(CommuteFixture.FALLBACK_MIN);
    }

    // ---------------------------------------------------------------- 开放时间四态

    /** 构造一个只含 categoryRules 查询返回空的 provider 快照，便于独立测 openPeriodOf。 */
    private JpaRuleDataProvider.ValidationDataSnapshot snapshotWith(
            JpaRuleDataProvider.KnowledgeIndex knowledge,
            java.util.Map<String, java.util.Map<Integer, List<JpaRuleDataProvider.OpenPeriodRow>>> periods) {
        return new JpaRuleDataProvider.ValidationDataSnapshot(
                List.<CategoryRule>of(), knowledge, periods,
                CommuteFixture.empty(), TagMapping.empty(), AliasMapping.empty());
    }

    private static JpaRuleDataProvider.KnowledgeIndex knowledgeOf(PoiKnowledge... items) {
        java.util.Map<String, PoiKnowledge> byAmap = new java.util.LinkedHashMap<>();
        java.util.Map<String, PoiKnowledge> byName = new java.util.LinkedHashMap<>();
        for (PoiKnowledge k : items) {
            if (k.amapPoiId() != null) {
                byAmap.put(k.amapPoiId(), k);
            }
            byName.put(PoiKeys.normalizeName(k.name()), k);
        }
        return new JpaRuleDataProvider.KnowledgeIndex(byAmap, byName);
    }

    @Test
    void openPeriodReturnsNullWhenPoiUnknown() {
        JpaRuleDataProvider.ValidationDataSnapshot snap = snapshotWith(
                knowledgeOf(), java.util.Map.of());

        assertThat(snap.openPeriodOf(item("UNKNOWN", "不存在的地方"), MONDAY)).isNull();
    }

    @Test
    void openPeriodReturnsNullWhenNoOpenRowsAtAll() {
        JpaRuleDataProvider.ValidationDataSnapshot snap = snapshotWith(
                knowledgeOf(new PoiKnowledge("B1", "某地", "museum_art", null, null, List.of(), null)),
                java.util.Map.of());

        // 完全没有开放行 → null（R2.3 记 NO_OPEN_PERIOD unknown）
        assertThat(snap.openPeriodOf(item("B1", "某地"), MONDAY)).isNull();
    }

    @Test
    void openPeriodMarksWeeklyClosedWhenTargetWeekdayMissing() {
        JpaRuleDataProvider.OpenPeriodRow seg = new JpaRuleDataProvider.OpenPeriodRow(LocalTime.of(9, 0), LocalTime.of(17, 30), LocalTime.of(17, 0), null, null);
        // 只有周一，查周二 → 周闭馆
        JpaRuleDataProvider.ValidationDataSnapshot snap = snapshotWith(
                knowledgeOf(new PoiKnowledge("B1", "陈家祠", "museum_art", null, null, List.of(), null)),
                java.util.Map.of("B1", java.util.Map.of(1, List.of(seg))));

        OpenPeriodInfo info = snap.openPeriodOf(item("B1", "陈家祠"), TUESDAY);

        assertThat(info).isNotNull();
        assertThat(info.closed()).isTrue();
        assertThat(info.segments()).isEmpty();
    }

    @Test
    void openPeriodReturnsSegmentsWhenWeekdayMatches() {
        JpaRuleDataProvider.OpenPeriodRow seg = new JpaRuleDataProvider.OpenPeriodRow(LocalTime.of(9, 0), LocalTime.of(17, 30), LocalTime.of(17, 0), null, null);
        JpaRuleDataProvider.ValidationDataSnapshot snap = snapshotWith(
                knowledgeOf(new PoiKnowledge("B1", "陈家祠", "museum_art", null, null, List.of(), null)),
                java.util.Map.of("B1", java.util.Map.of(1, List.of(seg))));

        OpenPeriodInfo info = snap.openPeriodOf(item("B1", "陈家祠"), MONDAY);

        assertThat(info).isNotNull();
        // closed=false 表示非闭馆日（openPeriodInfo 契约：closed=true 才是闭馆）
        assertThat(info.closed()).isFalse();
        assertThat(info.segments()).hasSize(1);
        assertThat(info.segments().get(0).openTime()).isEqualTo(LocalTime.of(9, 0));
        assertThat(info.segments().get(0).closeTime()).isEqualTo(LocalTime.of(17, 30));
    }

    @Test
    void openPeriodReturnsAllSegmentsForLunchBreak() {
        JpaRuleDataProvider.OpenPeriodRow morning = new JpaRuleDataProvider.OpenPeriodRow(LocalTime.of(9, 0), LocalTime.of(12, 0), LocalTime.of(11, 30), null, null);
        JpaRuleDataProvider.OpenPeriodRow afternoon = new JpaRuleDataProvider.OpenPeriodRow(LocalTime.of(13, 30), LocalTime.of(17, 0), LocalTime.of(16, 30), null, null);
        JpaRuleDataProvider.ValidationDataSnapshot snap = snapshotWith(
                knowledgeOf(new PoiKnowledge("B1", "某馆", "museum_art", null, null, List.of(), null)),
                java.util.Map.of("B1", java.util.Map.of(1, List.of(morning, afternoon))));

        OpenPeriodInfo info = snap.openPeriodOf(item("B1", "某馆"), MONDAY);

        assertThat(info).isNotNull();
        assertThat(info.closed()).isFalse();
        assertThat(info.segments()).hasSize(2);
        assertThat(info.segments().get(0).openTime()).isEqualTo(LocalTime.of(9, 0));
        assertThat(info.segments().get(1).openTime()).isEqualTo(LocalTime.of(13, 30));
    }

    @Test
    void closedDateTakesPrecedenceOverWeeklyRows() {
        JpaRuleDataProvider.OpenPeriodRow seg = new JpaRuleDataProvider.OpenPeriodRow(LocalTime.of(9, 0), LocalTime.of(17, 30), LocalTime.of(17, 0), null, null);
        PoiKnowledge withClosed = new PoiKnowledge("B1", "石室圣心大教堂", "temple_tower",
                null, null,
                List.of(new com.journey.domain.validation.data.ClosedDate(MONDAY, "每月第三个周日")),
                null);
        JpaRuleDataProvider.ValidationDataSnapshot snap = snapshotWith(
                knowledgeOf(withClosed),
                java.util.Map.of("B1", java.util.Map.of(1, List.of(seg))));

        OpenPeriodInfo info = snap.openPeriodOf(item("B1", "石室圣心大教堂"), MONDAY);

        assertThat(info).isNotNull();
        assertThat(info.closed()).isTrue();
    }

    @Test
    void knowledgeLookupFallsBackToNormalizedName() {
        PoiKnowledge knowledge = new PoiKnowledge("B00140B59N", "陈家祠", "museum_art",
                null, null, List.of(), null);
        JpaRuleDataProvider.KnowledgeIndex index = knowledgeOf(knowledge);

        // amapPoiId 不匹配，但名称匹配
        assertThat(index.find(item("WRONG_ID", "陈家祠"))).isNotNull();
        // 名称带括号也能匹配
        PoiKnowledge gzMuseum = new PoiKnowledge("B00140T14E", "广州博物馆(镇海楼展区)", "museum_art",
                null, null, List.of(), null);
        assertThat(knowledgeOf(gzMuseum).find(item(null, "广州博物馆（镇海楼展区）"))).isNotNull();
    }

    @Test
    void knowledgeLookupPrefersAmapIdOverName() {
        PoiKnowledge byId = new PoiKnowledge("B1", "甲", "museum_art", null, null, List.of(), null);
        PoiKnowledge byName = new PoiKnowledge("B2", "乙", "garden_park", null, null, List.of(), null);
        JpaRuleDataProvider.KnowledgeIndex index = knowledgeOf(byId, byName);

        // amapId 命中 B1，名称「乙」虽然匹配 B2，但 amapId 优先
        assertThat(index.find(item("B1", "乙")).amapPoiId()).isEqualTo("B1");
    }

    @Test
    void categoryRulesQueryIsWiredFromJdbc() {
        given(jdbc.query(anyString(), org.mockito.ArgumentMatchers.<RowMapper<CategoryRule>>any()))
                .willReturn(List.of(
                        new CategoryRule(1L, "museum_art", "1401", 120, "INDOOR", 100, 90)));

        List<CategoryRule> rules = provider.categoryRules();

        assertThat(rules).hasSize(1);
        assertThat(rules.get(0).ruleKey()).isEqualTo("museum_art");
        assertThat(rules.get(0).durationMin()).isEqualTo(120);
    }
}