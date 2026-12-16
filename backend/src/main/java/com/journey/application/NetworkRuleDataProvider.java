package com.journey.application;

import com.journey.domain.map.MapPoint;
import com.journey.domain.map.MapServiceException;
import com.journey.domain.map.PoiCandidate;
import com.journey.domain.map.PoiSearchQuery;
import com.journey.domain.map.PoiSearchService;
import com.journey.domain.map.RouteProvider;
import com.journey.domain.map.RouteQuery;
import com.journey.domain.map.RouteResult;
import com.journey.domain.validation.data.CommuteOutcome;
import com.journey.domain.validation.data.PoiLookup;
import com.journey.domain.validation.data.RuleDataProvider;
import com.journey.domain.validation.model.DayPlan;
import com.journey.domain.validation.model.PlanItem;
import com.journey.domain.validation.model.TripInput;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;

/**
 * 联网版 {@link RuleDataProvider} 装饰器（3.7 §4）。
 *
 * <p>包装本地快照 provider：<b>本地数据方法全部委托</b>，只覆写三个联网方法：
 * <ul>
 *   <li>{@link #supportsNetworkRules()} = true —— 让 R1.1/R1.2/R2.1/R2.2 真实产出</li>
 *   <li>{@link #poiLookupOf} —— 有 amapPoiId 先 detail，否则 searchPoi（最多 3 条）</li>
 *   <li>{@link #commuteOutcome} —— 起终点坐标走路径规划</li>
 * </ul>
 *
 * <p><b>失败口径</b>（任务书协调事项）：
 * <ul>
 *   <li>{@link MapServiceException} → {@code PoiLookup.failed(reason)} /
 *       {@code CommuteOutcome.failed(reason)}，<b>保留原因码</b>供 evidence.unknownReason</li>
 *   <li>适配器返回 null（无路线 / POI 不存在）→ {@code failed(null)}，不是 0 分钟</li>
 *   <li>检索成功但无结果 → {@code PoiLookup.found(List.of())}，
 *       <b>不冒充 unknown</b>（3.5 的约定）</li>
 * </ul>
 *
 * <p><b>R1.2 跨城候选</b>：检索时 city 只作提示、<b>不锁死</b>；
 * B 的适配器 {@code citylimit=false} 已满足，这里不再加城市过滤。
 */
public class NetworkRuleDataProvider implements RuleDataProvider {

    private static final Logger log = LoggerFactory.getLogger(NetworkRuleDataProvider.class);

    /** R1.1 只要 Top3 作证据。 */
    /** TopN 的默认值；实际值由配置 rules.r1_1.top-n 提供。 */
    static final int TOP_N = 3;

    private final RuleDataProvider local;
    private final PoiSearchService poiSearch;
    /** 阶段五 5.3：R1.1 候选 TopN 从配置读。 */
    private final ConfigService configService;
    private final RouteProvider routeProvider;

    @org.springframework.beans.factory.annotation.Autowired
    public NetworkRuleDataProvider(RuleDataProvider local,
                                   PoiSearchService poiSearch,
                                   RouteProvider routeProvider,
                                       ConfigService configService) {
        this.local = local;
        this.poiSearch = poiSearch;
        this.routeProvider = routeProvider;
        this.configService = configService;
    }

    /** 测试兼容构造（阶段五 5.3）：不传 ConfigService 时用默认 TopN。 */
    public NetworkRuleDataProvider(RuleDataProvider local,
                                   PoiSearchService poiSearch,
                                   RouteProvider routeProvider) {
        this(local, poiSearch, routeProvider, null);
    }

    // ---------------------------------------------------------------- 联网开关

    @Override
    public boolean supportsNetworkRules() {
        return true;
    }

    // ---------------------------------------------------------------- POI 检索

    /**
     * 单项 POI 检索。
     *
     * <p>策略：有 {@code amapPoiId} 时先查 detail（精确）；detail 为空再退回按名称检索
     * （用户给错 ID 或 ID 已下架时仍可能找到）。
     */
    @Override
    public PoiLookup poiLookupOf(TripInput trip, PlanItem item) {
        if (item == null) {
            return PoiLookup.found(List.of());
        }
        try {
            // 1) 精确：按 amapPoiId 取详情
            String amapPoiId = item.amapPoiId();
            if (amapPoiId != null && !amapPoiId.isBlank()) {
                PoiCandidate detail = poiSearch.detail(amapPoiId.trim());
                if (detail != null) {
                    return PoiLookup.found(List.of(detail));
                }
                // detail 为 null 表示该 ID 确实不存在，退回名称检索再确认一次
                log.debug("POI detail null for id={}, falling back to name search", amapPoiId);
            }

            // 2) 名称检索：city 只作提示，不锁死（R1.2 需要跨城候选）
            PoiSearchQuery query = new PoiSearchQuery(
                    item.poiName(),
                    trip == null ? null : trip.destinationCity(),
                    List.of(),
                    null,
                    null,
                    PoiSearchQuery.DEFAULT_PAGE,
                    topN());
            List<PoiCandidate> candidates = poiSearch.searchPoi(query);
            return PoiLookup.found(candidates == null ? List.of() : candidates);
        } catch (MapServiceException ex) {
            // 外部失败：保留原因码，绝不当成「没有匹配」
            log.debug("POI lookup failed for '{}': {}", item.poiName(), ex.reason());
            return PoiLookup.failed(ex.reason());
        }
    }

    // ---------------------------------------------------------------- 通勤

    /**
     * 通勤结果。
     *
     * <p>起点：首项用 {@code trip.origin()}，否则用上一项坐标；
     * <b>缺坐标直接 failed(null)</b>，不回退到 0 分钟。
     *
     * <p>交通方式：项级 {@code transportMode} 优先，否则用行程级；
     * TRANSIT 需要城市。
     */
    @Override
    public CommuteOutcome commuteOutcome(TripInput trip, DayPlan day,
                                         PlanItem previous, PlanItem current) {
        if (current == null || trip == null) {
            return CommuteOutcome.failed(null);
        }

        MapPoint origin;
        if (previous == null) {
            if (trip.origin() == null
                    || trip.origin().lng() == null || trip.origin().lat() == null) {
                // 缺出发地坐标：路径不可用（不是 0 分钟）
                return CommuteOutcome.failed(null);
            }
            origin = new MapPoint(trip.origin().lng(), trip.origin().lat());
        } else {
            if (previous.lng() == null || previous.lat() == null) {
                return CommuteOutcome.failed(null);
            }
            origin = new MapPoint(previous.lng(), previous.lat());
        }
        if (current.lng() == null || current.lat() == null) {
            return CommuteOutcome.failed(null);
        }
        MapPoint destination = new MapPoint(current.lng(), current.lat());

        String mode = current.transportMode() != null && !current.transportMode().isBlank()
                ? current.transportMode()
                : trip.transportMode();
        String city = trip.destinationCity();

        try {
            RouteResult result = routeProvider.direction(
                    new RouteQuery(origin, destination, mode, city));
            if (result == null) {
                // 无可用路线：负缓存已在装饰器落库，这里记为失败（无原因码）
                return CommuteOutcome.failed(null);
            }
            return CommuteOutcome.ok(result.durationMin());
        } catch (MapServiceException ex) {
            log.debug("Commute failed: {}", ex.reason());
            return CommuteOutcome.failed(ex.reason());
        }
    }

    /**
     * 保留 {@code commuteMinutes} 的委托语义：联网实现下不再使用
     * （调度器走 {@link #commuteOutcome}），这里委托本地实现以便兼容。
     */
    @Override
    public Integer commuteMinutes(TripInput trip, DayPlan day,
                                  PlanItem previous, PlanItem current) {
        CommuteOutcome outcome = commuteOutcome(trip, day, previous, current);
        return outcome.minutes();
    }

    // ---------------------------------------------------------------- 别名委托（A 的 3.5 跨阶段别名）

    /**
     * 委托本地的别名集合（R1.1 精确别名匹配用）。
     *
     * <p><b>只委托，不实现别名规则</b>：本类负责联网数据，别名口径属 A 的 3.5，
     * 已由 {@code JpaRuleDataProvider} 从 {@code data/alias_mapping.json} 加载。
     */
    @Override
    public java.util.Set<String> aliasesOf(String amapPoiId) {
        return local.aliasesOf(amapPoiId);
    }

    /** 委托本地的规范名（R1.1 的 ALIAS 证据展示）。 */
    @Override
    public String canonicalNameOf(String amapPoiId) {
        return local.canonicalNameOf(amapPoiId);
    }

    // ---------------------------------------------------------------- 本地委托

    @Override
    public List<com.journey.domain.validation.data.CategoryRule> categoryRules() {
        return local.categoryRules();
    }

    @Override
    public com.journey.domain.validation.data.PoiKnowledge knowledgeOf(PlanItem item) {
        return local.knowledgeOf(item);
    }

    @Override
    public com.journey.domain.validation.data.OpenPeriodInfo openPeriodOf(
            PlanItem item, java.time.LocalDate date) {
        return local.openPeriodOf(item, date);
    }

    @Override
    public com.journey.domain.validation.data.PriceRange priceOf(PlanItem item) {
        return local.priceOf(item);
    }

    @Override
    public java.util.Set<String> tagsOf(PlanItem item) {
        return local.tagsOf(item);
    }
    /** 当前生效的 R1.1 候选 TopN（热生效）。 */
    private int topN() {
        return configService == null ? TOP_N : configService.r11TopN();
    }

}