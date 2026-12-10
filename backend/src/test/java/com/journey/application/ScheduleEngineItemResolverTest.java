package com.journey.application;

import com.journey.domain.validation.ValidationFixtures;
import com.journey.domain.validation.data.CategoryRule;
import com.journey.domain.validation.data.OpenPeriodInfo;
import com.journey.domain.validation.data.PoiKnowledge;
import com.journey.domain.validation.data.PriceRange;
import com.journey.domain.validation.data.RuleDataProvider;
import com.journey.domain.validation.model.DayPlan;
import com.journey.domain.validation.model.PlanItem;
import com.journey.domain.validation.model.TripInput;
import com.journey.infra.entity.TripItemEntity;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link ScheduleEngineItemResolver} 单元测试：验证行程项按类别规则 / 知识库覆盖 / 兜底三档补齐。
 */
class ScheduleEngineItemResolverTest {

    /** 最小数据提供方：可配置类别规则与知识库。 */
    private static RuleDataProvider dataOf(List<CategoryRule> rules, PoiKnowledge knowledge) {
        return new RuleDataProvider() {
            @Override
            public List<CategoryRule> categoryRules() {
                return rules;
            }

            @Override
            public PoiKnowledge knowledgeOf(PlanItem item) {
                return knowledge;
            }

            @Override
            public OpenPeriodInfo openPeriodOf(PlanItem item, LocalDate date) {
                return null;
            }

            @Override
            public Integer commuteMinutes(TripInput trip, DayPlan day, PlanItem previous, PlanItem current) {
                return 10;
            }

            @Override
            public Set<String> tagsOf(PlanItem item) {
                return Set.of();
            }
        };
    }

    private static TripItemEntity item(String name, String amapId) {
        TripItemEntity entity = new TripItemEntity();
        entity.setPoiNameSnapshot(name);
        entity.setAmapPoiId(amapId);
        entity.setOrderNo(1);
        return entity;
    }

    // ---------------------------------------------------------------- 命中类别规则

    @Test
    void resolvesFromCategoryRuleKey() {
        RuleDataProvider data = dataOf(
                List.of(new CategoryRule(1L, "museum_art", "1401", 120, "INDOOR", 100, 90)),
                new PoiKnowledge("B00140B59N", "陈家祠", "museum_art",
                        null, null, List.of(), null));

        TripItemEntity entity = item("陈家祠", "B00140B59N");
        new ScheduleEngineItemResolver(data).resolve(entity);

        assertThat(entity.getDurationMin()).isEqualTo(120);
        assertThat(entity.getDurationSource()).isEqualTo("poi_category_rule@v1");
        assertThat(entity.getEnvironment()).isEqualTo("INDOOR");
        assertThat(entity.getCategoryRuleId()).isEqualTo(1L);
        assertThat(entity.getRulesetVersion()).isNotBlank();
    }

    // ---------------------------------------------------------------- 知识库覆盖优先

    @Test
    void knowledgeOverrideWinsOverCategoryRule() {
        RuleDataProvider data = dataOf(
                List.of(new CategoryRule(1L, "museum_art", "1401", 120, "INDOOR", 100, 90)),
                new PoiKnowledge("B00140B59N", "陈家祠", "museum_art",
                        // 覆盖为 60 分钟 / INDOOR
                        60, "INDOOR", List.of(), null));

        TripItemEntity entity = item("陈家祠", "B00140B59N");
        new ScheduleEngineItemResolver(data).resolve(entity);

        assertThat(entity.getDurationMin()).isEqualTo(60);
        assertThat(entity.getEnvironment()).isEqualTo("INDOOR");
    }

    @Test
    void knowledgeEnvironmentOverrideApplied() {
        // 广州塔：类别 temple_tower 默认 OUTDOOR，知识库覆盖为 INDOOR
        RuleDataProvider data = dataOf(
                List.of(new CategoryRule(4L, "temple_tower", "110205", 45, "OUTDOOR", 70, 90)),
                new PoiKnowledge("B00140WBI1", "广州塔", "temple_tower",
                        90, "INDOOR", List.of(), null));

        TripItemEntity entity = item("广州塔", "B00140WBI1");
        new ScheduleEngineItemResolver(data).resolve(entity);

        assertThat(entity.getDurationMin()).isEqualTo(90);
        assertThat(entity.getEnvironment()).isEqualTo("INDOOR");
    }

    // ---------------------------------------------------------------- 未命中兜底

    @Test
    void fallsBackWhenNoCategoryMatches() {
        RuleDataProvider data = dataOf(List.of(), null);

        TripItemEntity entity = item("某不知名地点", null);
        new ScheduleEngineItemResolver(data).resolve(entity);

        // 兜底：90 分钟 / fallback_rule / UNKNOWN，与 2.4 口径一致
        assertThat(entity.getDurationMin()).isEqualTo(90);
        assertThat(entity.getDurationSource()).isEqualTo("fallback_rule");
        assertThat(entity.getEnvironment()).isEqualTo("UNKNOWN");
        assertThat(entity.getCategoryRuleId()).isNull();
    }

    @Test
    void fallsBackWhenKnowledgeExistsButNoRuleKey() {
        // 知识库有条目但无 categoryRuleKey，且规则 pattern 匹配不上
        RuleDataProvider data = dataOf(
                List.of(new CategoryRule(1L, "museum_art", "1401", 120, "INDOOR", 100, 90)),
                new PoiKnowledge(null, "某地点", null, null, null, List.of(), null));

        TripItemEntity entity = item("某地点", null);
        new ScheduleEngineItemResolver(data).resolve(entity);

        assertThat(entity.getDurationMin()).isEqualTo(90);
        assertThat(entity.getDurationSource()).isEqualTo("fallback_rule");
    }

    // ---------------------------------------------------------------- buffer 默认值

    @Test
    void fillsDefaultBufferWhenMissing() {
        RuleDataProvider data = dataOf(List.of(), null);

        TripItemEntity entity = item("某地", null);
        entity.setBufferMin(null);
        new ScheduleEngineItemResolver(data).resolve(entity);

        assertThat(entity.getBufferMin()).isEqualTo(ItemResolver.DEFAULT_BUFFER_MIN);
    }

    @Test
    void keepsExplicitBuffer() {
        RuleDataProvider data = dataOf(List.of(), null);

        TripItemEntity entity = item("某地", null);
        entity.setBufferMin(25);
        new ScheduleEngineItemResolver(data).resolve(entity);

        assertThat(entity.getBufferMin()).isEqualTo(25);
    }

    @Test
    void fillsBooleanDefaults() {
        RuleDataProvider data = dataOf(List.of(), null);

        TripItemEntity entity = item("某地", null);
        entity.setFixedBooking(null);
        entity.setMustVisit(null);
        new ScheduleEngineItemResolver(data).resolve(entity);

        assertThat(entity.getFixedBooking()).isFalse();
        assertThat(entity.getMustVisit()).isFalse();
    }

    // ---------------------------------------------------------------- 复用 2.5 夹具

    @Test
    void resolvesWithValidationFixturesData() {
        ValidationFixtures.FakeData data = ValidationFixtures.data();

        TripItemEntity entity = item("任意", null);
        new ScheduleEngineItemResolver(data).resolve(entity);

        // 夹具里规则 pattern 覆盖常见类型；无法匹配时走兜底，但字段必须全部有值
        assertThat(entity.getDurationMin()).isNotNull().isPositive();
        assertThat(entity.getDurationSource()).isNotBlank();
        assertThat(entity.getEnvironment()).isNotBlank();
        assertThat(entity.getBufferMin()).isEqualTo(ItemResolver.DEFAULT_BUFFER_MIN);
    }
}