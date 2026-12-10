package com.journey.domain.validation.data;

import com.journey.domain.validation.model.DayPlan;
import com.journey.domain.validation.model.PlanItem;
import com.journey.domain.validation.model.TripInput;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;

/**
 * 规则引擎的数据提供方（领域接口）。
 *
 * <p>阶段二由应用层实现为内存/固定夹具或 JPA 仓储查询；规则引擎本身只依赖本接口，
 * 不直接访问数据库、缓存或知识库，保证单测可复现。
 */
public interface RuleDataProvider {

    /** 全部类别规则（{@code poi_category_rule}）；无数据返回空列表。 */
    List<CategoryRule> categoryRules();

    /** 行程项的 POI 知识；无记录返回 null。 */
    PoiKnowledge knowledgeOf(PlanItem item);

    /** 价格区间；默认取 POI 知识中的价格，无记录或缺失返回 null（R4.2 unknown）。 */
    default PriceRange priceOf(PlanItem item) {
        PoiKnowledge knowledge = knowledgeOf(item);
        return knowledge == null ? null : knowledge.price();
    }

    /** 指定日期的开放信息；无数据返回 null（R2.3 记 unknown）。 */
    OpenPeriodInfo openPeriodOf(PlanItem item, LocalDate date);

    /**
     * 上一站（或出发地）到当前项的通勤分钟。
     *
     * @param previous 当天上一项；首项为 null
     * @return 通勤分钟；返回 null 表示路径不可用（该项及后续时刻置空）
     */
    Integer commuteMinutes(TripInput trip, DayPlan day, PlanItem previous, PlanItem current);

    /**
     * 行程项可匹配的偏好标签（R4.1）。
     *
     * <p>默认取项快照自带标签；实现方可扩展为知识库标签映射。
     */
    default Set<String> tagsOf(PlanItem item) {
        return item.tags() == null ? Set.of() : Set.copyOf(item.tags());
    }
}
