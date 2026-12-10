package com.journey.application;

import com.journey.domain.validation.data.CategoryRule;
import com.journey.domain.validation.data.PoiKnowledge;
import com.journey.domain.validation.data.RuleDataProvider;
import com.journey.domain.validation.engine.EngineConfig;
import com.journey.domain.validation.engine.ResolvedCategory;
import com.journey.domain.validation.engine.ScheduleEngine;
import com.journey.domain.validation.model.PlanItem;
import com.journey.infra.entity.TripItemEntity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.List;

/**
 * 用 2.5 的 {@link ScheduleEngine} 补齐行程项的解析字段（替代 2.4 的固定兜底）。
 *
 * <p>解析顺序（与引擎一致）：
 * <ol>
 *   <li>知识库覆盖：{@code duration_override_min} / {@code environment_override} 优先</li>
 *   <li>类别规则：按 {@code category_rule_key} 或高德 type/typecode 匹配，
 *       回填 {@code categoryRuleId} / {@code durationMin} / {@code durationSource} / {@code environment}</li>
 *   <li>未命中：兜底 {@code fallbackDurationMin}（90）/ {@code fallback_rule} / {@code UNKNOWN}</li>
 * </ol>
 *
 * <p>{@code bufferMin} 为空时补 {@link ItemResolver#DEFAULT_BUFFER_MIN}。
 */
@Component
public class ScheduleEngineItemResolver implements ItemResolver {

    private static final Logger log = LoggerFactory.getLogger(ScheduleEngineItemResolver.class);

    private final ScheduleEngine scheduleEngine;
    private final RuleDataProvider dataProvider;
    private final EngineConfig config;

    @Autowired
    public ScheduleEngineItemResolver(RuleDataProvider dataProvider) {
        this.dataProvider = dataProvider;
        this.config = EngineConfig.defaults();
        this.scheduleEngine = new ScheduleEngine(config, dataProvider);
    }

    /** 供单测注入自定义配置。 */
    ScheduleEngineItemResolver(RuleDataProvider dataProvider, EngineConfig config) {
        this.dataProvider = dataProvider;
        this.config = config == null ? EngineConfig.defaults() : config;
        this.scheduleEngine = new ScheduleEngine(this.config, dataProvider);
    }

    @Override
    public void resolve(TripItemEntity item) {
        ResolvedCategory category = scheduleEngine.resolveCategory(toPlanItem(item));

        item.setCategoryRuleId(category.categoryRuleId());
        item.setDurationMin(category.durationMin());
        item.setDurationSource(category.durationSource());
        item.setEnvironment(category.environment());
        // environmentSource 与 durationSource 同源：知识库覆盖或类别规则
        item.setEnvironmentSource(category.durationSource());
        item.setRulesetVersion(config.rulesetVersion());

        if (item.getBufferMin() == null) {
            item.setBufferMin(ItemResolver.DEFAULT_BUFFER_MIN);
        }
        if (item.getFixedBooking() == null) {
            item.setFixedBooking(Boolean.FALSE);
        }
        if (item.getMustVisit() == null) {
            item.setMustVisit(Boolean.FALSE);
        }

        log.debug("Resolved item '{}' -> ruleKey={}, {}min, {}, source={}",
                item.getPoiNameSnapshot(), category.ruleKey(),
                category.durationMin(), category.environment(), category.durationSource());
    }

    /**
     * 由实体构造最小 {@link PlanItem}（只填类别匹配需要的字段）。
     *
     * <p>{@code categoryRuleKey} 取自知识库，使引擎优先按键匹配；
     * 知识库无记录时退化为按高德 type/typecode 匹配。
     */
    private PlanItem toPlanItem(TripItemEntity entity) {
        PlanItem probe = new PlanItem(
                entity.getId(),
                entity.getOrderNo(),
                entity.getAmapPoiId(),
                entity.getPoiNameSnapshot(),
                toDouble(entity.getLngSnapshot()),
                toDouble(entity.getLatSnapshot()),
                null,
                null,
                null,
                entity.getDurationMin(),
                entity.getDurationSource(),
                entity.getEnvironment(),
                entity.getRequestedStartTime(),
                entity.getDeclaredCommuteMin(),
                entity.getBufferMin(),
                entity.getTransportMode(),
                entity.getFixedBooking(),
                entity.getMustVisit(),
                List.of());

        PoiKnowledge knowledge = dataProvider.knowledgeOf(probe);
        if (knowledge == null || knowledge.categoryRuleKey() == null) {
            return probe;
        }
        return new PlanItem(
                probe.itemId(),
                probe.orderNo(),
                probe.amapPoiId(),
                probe.poiName(),
                probe.lng(),
                probe.lat(),
                knowledge.categoryRuleKey(),
                probe.poiType(),
                probe.poiTypecode(),
                probe.durationMin(),
                probe.durationSource(),
                probe.environment(),
                probe.requestedStartTime(),
                probe.declaredCommuteMin(),
                probe.bufferMin(),
                probe.transportMode(),
                probe.fixedBooking(),
                probe.mustVisit(),
                probe.tags());
    }

    private static Double toDouble(BigDecimal value) {
        return value == null ? null : value.doubleValue();
    }

    /** 供诊断：列出该 provider 提供的类别规则数量。 */
    @SuppressWarnings("unused")
    int categoryRuleCount() {
        List<CategoryRule> rules = dataProvider.categoryRules();
        return rules == null ? 0 : rules.size();
    }
}