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
 *
 * <p><b>阶段三 3.5 扩展</b>：R1.1/R1.2 需要 POI 检索，R2.1/R2.2 需要带失败原因的通勤结果。
 * 联网实现（D 的 3.7）覆写 {@link #supportsNetworkRules()}、{@link #poiLookupOf} 与
 * {@link #commuteOutcome}；阶段二夹具保持默认值，不产出联网规则发现。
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
     * 通勤结果（含失败原因），调度器使用。默认包装 {@link #commuteMinutes}：
     * 返回 null 视为本地路径失败（无外部原因码）。
     *
     * <p>联网实现覆写本方法，失败时返回 {@link CommuteOutcome#failed} 携带原因码，
     * 供 R2.1/R2.2/R2.3/R2.4 写入 {@code evidence.unknownReason}。
     */
    default CommuteOutcome commuteOutcome(TripInput trip, DayPlan day,
                                          PlanItem previous, PlanItem current) {
        Integer minutes = commuteMinutes(trip, day, previous, current);
        return minutes == null ? CommuteOutcome.failed(null) : CommuteOutcome.ok(minutes);
    }

    /**
     * 单项 POI 检索（R1.1/R1.2）。default 表示未接入：规则不产出 R1 发现。
     */
    default PoiLookup poiLookupOf(TripInput trip, PlanItem item) {
        return PoiLookup.unsupported();
    }

    /**
     * 候选 POI 的规范名与别名（R1.1 精确别名匹配），按 {@code amapPoiId} 索引。
     *
     * <p>默认空集：阶段二夹具与未接入别名数据时，R1.1 只按 Jaro-Winkler 判定。
     * <b>规则层禁止</b>把「输入项 amapPoiId 与候选相同」直接当 PASS——虚构名 + 真实 ID
     * （标注样本 L12）必须仍为 fail。
     *
     * @return 原始名称集合（canonicalName + aliases）；无映射返回空集
     */
    default Set<String> aliasesOf(String amapPoiId) {
        return Set.of();
    }

    /**
     * 候选 POI 的高德 detail 规范名（仅用于 R1.1 的 ALIAS 证据展示）。
     *
     * @return 规范名；无别名映射返回 null
     */
    default String canonicalNameOf(String amapPoiId) {
        return null;
    }

    /**
     * 是否启用联网规则（R1.1/R1.2/R2.1/R2.2）。
     *
     * <p>联网实现必须覆写为 {@code true}；阶段二本地夹具保持 {@code false}，
     * 避免历史场景因新增 R2.1/R2.2 的 N/A 发现而回归。
     */
    default boolean supportsNetworkRules() {
        return false;
    }

    /**
     * 行程项可匹配的偏好标签（R4.1）。
     *
     * <p>默认取项快照自带标签；实现方可扩展为知识库标签映射。
     */
    default Set<String> tagsOf(PlanItem item) {
        return item.tags() == null ? Set.of() : Set.copyOf(item.tags());
    }
}
