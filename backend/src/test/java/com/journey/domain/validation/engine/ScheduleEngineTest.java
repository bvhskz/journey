package com.journey.domain.validation.engine;

import com.journey.domain.enums.RuleCode;
import com.journey.domain.validation.ValidationFixtures;
import com.journey.domain.validation.data.RuleDataProvider;
import com.journey.domain.validation.model.DayPlan;
import com.journey.domain.validation.model.PlanItem;
import com.journey.domain.validation.model.TripInput;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.journey.domain.validation.ValidationFixtures.data;
import static com.journey.domain.validation.ValidationFixtures.item;
import static com.journey.domain.validation.ValidationFixtures.trip;
import static org.assertj.core.api.Assertions.assertThat;

class ScheduleEngineTest {

    private final EngineConfig config = EngineConfig.defaults();

    @Test
    void computesEarliestPlannedAndEndWithCommuteAndBuffer() {
        TripInput input = trip(item(1, "陈家祠", 113.0, 23.0).durationMin(60).build());
        ScheduleResult result = new ScheduleEngine(config, data()).schedule(input);

        ItemSchedule item = result.days().get(0).items().get(0);
        assertThat(item.earliestStartMin()).isEqualTo(9 * 60 + 10 + 10);
        assertThat(item.plannedStartMin()).isEqualTo(9 * 60 + 20);
        assertThat(item.endMin()).isEqualTo(9 * 60 + 80);
        assertThat(item.plannedStartText()).isEqualTo("09:20");
        assertThat(item.endText()).isEqualTo("10:20");
    }

    @Test
    void defaultDayStartUsesEngineConfigWhenDayHasNoStartTime() {
        TripInput input = trip().day(1, ValidationFixtures.DATE, null,
                List.of(item(1, "陈家祠", 113.0, 23.0).durationMin(60).build())).build();
        EngineConfig eight = EngineConfig.builder().defaultDayStart("08:00").build();
        ScheduleResult result = new ScheduleEngine(eight, data()).schedule(input);

        ItemSchedule item = result.days().get(0).items().get(0);
        assertThat(item.earliestStartMin()).isEqualTo(8 * 60 + 20);
        assertThat(item.plannedStartText()).isEqualTo("08:20");
    }

    @Test
    void requestedTimeLaterThanEarliestWins() {
        TripInput input = trip(item(1, "陈家祠", 113.0, 23.0)
                .durationMin(60).requestedStartTime("10:00").build());
        ItemSchedule item = new ScheduleEngine(config, data()).schedule(input)
                .days().get(0).items().get(0);

        assertThat(item.earliestStartMin()).isEqualTo(9 * 60 + 20);
        assertThat(item.plannedStartMin()).isEqualTo(10 * 60);
        assertThat(item.endMin()).isEqualTo(11 * 60);
    }

    @Test
    void requestedTimeEarlierThanEarliestIsIgnored() {
        TripInput input = trip(item(1, "陈家祠", 113.0, 23.0)
                .durationMin(60).requestedStartTime("08:00").build());
        ItemSchedule item = new ScheduleEngine(config, data()).schedule(input)
                .days().get(0).items().get(0);

        assertThat(item.plannedStartMin()).isEqualTo(9 * 60 + 20);
        assertThat(item.endMin()).isEqualTo(9 * 60 + 80);
    }

    @Test
    void nullBufferUsesDefaultBuffer() {
        TripInput input = trip(item(1, "陈家祠", 113.0, 23.0)
                .durationMin(60).bufferMin(null).build());
        ItemSchedule item = new ScheduleEngine(config, data()).schedule(input)
                .days().get(0).items().get(0);

        assertThat(item.bufferMin()).isEqualTo(10);
        assertThat(item.earliestStartMin()).isEqualTo(9 * 60 + 10 + 10);
    }

    @Test
    void knowledgeOverrideTakesPrecedenceOverCategoryRule() {
        RuleDataProvider data = data()
                .rule(1, "museum_art", "1401", 120, "INDOOR", 100)
                .knowledge("陈家祠", "museum_art", 60, "OUTDOOR", null);

        TripInput input = trip(item(1, "陈家祠", 113.0, 23.0)
                .categoryRuleKey("museum_art").build());
        ResolvedCategory category = new ScheduleEngine(config, data).resolveCategory(
                input.days().get(0).items().get(0));

        assertThat(category.matched()).isTrue();
        assertThat(category.categoryRuleId()).isEqualTo(1L);
        assertThat(category.durationMin()).isEqualTo(60);
        assertThat(category.environment()).isEqualTo("OUTDOOR");
        assertThat(category.durationSource()).isEqualTo(ResolvedCategory.SOURCE_CATEGORY_RULE);
    }

    @Test
    void matchesCategoryByTypecodePrefix() {
        RuleDataProvider data = data()
                .rule(1, "museum_art", "1401|1402", 120, "INDOOR", 100);

        PlanItem item = item(1, "某博物馆", 113.0, 23.0)
                .poiTypecode("140100").build();
        ResolvedCategory category = new ScheduleEngine(config, data).resolveCategory(item);

        assertThat(category.matched()).isTrue();
        assertThat(category.durationMin()).isEqualTo(120);
        assertThat(category.environment()).isEqualTo("INDOOR");
    }

    @Test
    void matchesCategoryByTypeContains() {
        RuleDataProvider data = data()
                .rule(1, "museum_art", "博物馆|美术馆", 120, "INDOOR", 100);

        PlanItem item = item(1, "某博物馆", 113.0, 23.0)
                .poiType("科教文化服务;博物馆;博物馆").build();
        ResolvedCategory category = new ScheduleEngine(config, data).resolveCategory(item);

        assertThat(category.matched()).isTrue();
        assertThat(category.durationMin()).isEqualTo(120);
    }

    @Test
    void higherPriorityWinsWhenMultipleRulesMatch() {
        RuleDataProvider data = data()
                .rule(1, "high", "1401", 120, "INDOOR", 100)
                .rule(2, "low", "140100", 60, "OUTDOOR", 50);

        ResolvedCategory category = new ScheduleEngine(config, data).resolveCategory(
                item(1, "某馆", 113.0, 23.0).poiTypecode("140100").build());

        assertThat(category.categoryRuleId()).isEqualTo(1L);
    }

    @Test
    void longerTokenWinsWhenPriorityTies() {
        RuleDataProvider data = data()
                .rule(1, "short", "14", 60, "OUTDOOR", 50)
                .rule(2, "long", "1401", 120, "INDOOR", 50);

        ResolvedCategory category = new ScheduleEngine(config, data).resolveCategory(
                item(1, "某馆", 113.0, 23.0).poiTypecode("140100").build());

        assertThat(category.categoryRuleId()).isEqualTo(2L);
    }

    @Test
    void noMatchFallsBackAndEmitsUnknownCategoryWarning() {
        TripInput input = trip(item(1, "未知地点", 113.0, 23.0).durationMin(60).build());
        ScheduleResult result = new ScheduleEngine(config, data()).schedule(input);

        ResolvedCategory category = result.days().get(0).items().get(0).category();
        assertThat(category.matched()).isFalse();
        assertThat(category.durationMin()).isEqualTo(60);
        assertThat(category.durationSource()).isEqualTo(ResolvedCategory.SOURCE_FALLBACK);

        assertThat(result.auxiliaryFindings()).hasSize(1);
        var warning = result.auxiliaryFindings().get(0);
        assertThat(warning.ruleCode()).isEqualTo(RuleCode.UNKNOWN_CATEGORY);
        assertThat(warning.penalty()).isEqualTo(2);
        assertThat(warning.evidence()).containsEntry("reason", "UNKNOWN_CATEGORY");
        assertThat(warning.suggestion())
                .contains("「未知地点」未匹配到类别规则")
                .contains("兜底时长 60 分钟")
                .contains("补充类别规则");
    }

    @Test
    void missingDurationAndNoRuleUsesFallbackNinety() {
        TripInput input = trip(item(1, "未知地点", 113.0, 23.0).durationMin(null).build());
        ResolvedCategory category = new ScheduleEngine(config, data()).schedule(input)
                .days().get(0).items().get(0).category();

        assertThat(category.durationMin()).isEqualTo(90);
        assertThat(category.environment()).isEqualTo("UNKNOWN");
    }

    @Test
    void fallbackRuleKeyIsNotTreatedAsMatched() {
        RuleDataProvider data = data()
                .rule(7, "unknown_fallback", "", 90, "UNKNOWN", 0);

        ResolvedCategory category = new ScheduleEngine(config, data).resolveCategory(
                item(1, "未知地点", 113.0, 23.0).categoryRuleKey("unknown_fallback").build());

        assertThat(category.matched()).isFalse();
    }

    @Test
    void pathFailureBlanksCurrentAndSubsequentTimes() {
        RuleDataProvider data = data().failLeg("ORIGIN", "A").defaultCommute(10);
        TripInput input = trip(
                item(1, "A", 113.0, 23.0).build(),
                item(2, "B", 113.1, 23.0).build(),
                item(3, "C", 113.2, 23.0).build());

        DaySchedule day = new ScheduleEngine(config, data).schedule(input).days().get(0);

        assertThat(day.pathFailed()).isTrue();
        assertThat(day.items().get(0).scheduled()).isFalse();
        assertThat(day.items().get(0).endMin()).isNull();
        assertThat(day.items().get(1).endMin()).isNull();
        assertThat(day.items().get(2).endMin()).isNull();
        assertThat(day.daySpanMin()).isNull();
    }

    @Test
    void itemsAreScheduledByOrderNo() {
        TripInput input = trip(
                item(2, "第二站", 113.1, 23.0).build(),
                item(1, "第一站", 113.0, 23.0).build());

        DayPlan ordered = new ScheduleEngine(config, data()).schedule(input).days().get(0).day();
        DaySchedule day = new ScheduleEngine(config, data()).schedule(input).days().get(0);

        assertThat(day.items()).extracting(i -> i.item().orderNo()).containsExactly(1, 2);
        assertThat(ordered.items()).hasSize(2);
    }

    @Test
    void daySpanAndComponentTotalsAreComputed() {
        RuleDataProvider data = data().defaultCommute(10);
        TripInput input = trip(
                item(1, "A", 113.0, 23.0).durationMin(60).build(),
                item(2, "B", 113.1, 23.0).durationMin(60).build());

        DaySchedule day = new ScheduleEngine(config, data).schedule(input).days().get(0);

        // 09:00 起：A 09:20–10:20；B 10:40–11:40 → daySpan 160
        assertThat(day.commuteTotal()).isEqualTo(20);
        assertThat(day.durationTotal()).isEqualTo(120);
        assertThat(day.bufferTotal()).isEqualTo(20);
        assertThat(day.daySpanMin()).isEqualTo(160);
        assertThat(day.idleMin()).isZero();
    }

    @Test
    void requestedTimeCreatesIdleInsideDaySpan() {
        TripInput input = trip(item(1, "A", 113.0, 23.0)
                .durationMin(60).requestedStartTime("10:00").build());

        DaySchedule day = new ScheduleEngine(config, data()).schedule(input).days().get(0);

        // planned 10:00 – earliest 09:20 → idle 40
        assertThat(day.daySpanMin()).isEqualTo(120);
        assertThat(day.idleMin()).isEqualTo(40);
    }

    @Test
    void emptyDayHasNoSpan() {
        TripInput empty = ValidationFixtures.trip()
                .day(1, ValidationFixtures.DATE, ValidationFixtures.DAY_START, List.of())
                .build();

        DaySchedule day = new ScheduleEngine(config, data()).schedule(empty).days().get(0);

        assertThat(day.empty()).isTrue();
        assertThat(day.daySpanMin()).isNull();
        assertThat(day.pathFailed()).isFalse();
    }
}
