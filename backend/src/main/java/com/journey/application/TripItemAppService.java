package com.journey.application;

import com.journey.api.dto.TripDto;
import com.journey.api.dto.TripItemsUpdateReq;
import com.journey.api.error.BizException;
import com.journey.api.error.ErrorCode;
import com.journey.domain.enums.JobStatus;
import com.journey.infra.entity.TripDayEntity;
import com.journey.infra.entity.TripEntity;
import com.journey.infra.entity.TripItemEntity;
import com.journey.infra.repository.TripDayRepository;
import com.journey.infra.repository.TripItemRepository;
import com.journey.infra.repository.TripRepository;
import com.journey.infra.repository.ValidationJobRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 行程项编辑应用服务，实现 {@code PUT /api/trips/{id}/items}。
 *
 * <p><b>覆盖式保存</b>：以请求中的 {@code days} 为准重建 {@code trip_day}，
 * 以 {@code items} 为准重建 {@code trip_item}；请求里没有的旧项视为删除。
 *
 * <p><b>业务约束</b>（违反抛 42201）：
 * <ul>
 *   <li>每天最多 {@value #MAX_ITEMS_PER_DAY} 项</li>
 *   <li>固定预约项（{@code fixedBooking=true}）不可删除、不可跨天移动、不可换序</li>
 *   <li>item 的 dayNo 必须落在 days 声明的范围内</li>
 * </ul>
 *
 * <p><b>状态冲突</b>（抛 40901）：行程存在 QUEUED/RUNNING 的校验任务时拒绝保存，
 * 避免校验跑到一半输入被改。
 *
 * <p>{@code lock=true} 且行程为 DRAFT 时置为 READY。
 */
@Service
public class TripItemAppService {

    /** 阶段五 5.3：单日上限等参数从配置读。 */
    /** 当前生效的单日项目上限（热生效）。 */
    private int maxItemsPerDay() {
        return configService == null
                ? MAX_ITEMS_PER_DAY
                : configService.effective().maxItemsPerDay();
    }

    private final ConfigService configService;

    private static final Logger log = LoggerFactory.getLogger(TripItemAppService.class);

    /** 单日项目数上限的<b>默认值</b>；实际值由配置 rules.max-items-per-day 提供。 */
    static final int MAX_ITEMS_PER_DAY = 10;

    static final String STATUS_DRAFT = "DRAFT";
    static final String STATUS_READY = "READY";

    /** 阶段二 2.4 的兜底解析口径；2.7 接入 ScheduleEngine 后替换。 */
    static final int FALLBACK_DURATION_MIN = 90;
    static final String FALLBACK_DURATION_SOURCE = "fallback_rule";
    static final String FALLBACK_ENVIRONMENT = "UNKNOWN";
    static final String RULESET_VERSION = "1.0.0";

    static final LocalTime DEFAULT_DAY_START_TIME = LocalTime.of(9, 0);

    private static final DateTimeFormatter HH_MM = DateTimeFormatter.ofPattern("HH:mm");

    /**
     * 视为「运行中」的任务状态，用于 40901 判定。
     *
     * <p>只含 QUEUED / RUNNING。{@code PARTIAL} 属终态（{@code isFinished() == true}）：
     * 部分阶段失败但结果可用，行程输入应允许继续编辑。
     */
    private static final Set<JobStatus> ACTIVE_JOB_STATUSES =
            EnumSet.of(JobStatus.QUEUED, JobStatus.RUNNING);

    private final TripRepository tripRepository;
    private final TripDayRepository tripDayRepository;
    private final TripItemRepository tripItemRepository;
    private final ValidationJobRepository validationJobRepository;
    private final TripAppService tripAppService;
    private final ItemResolver itemResolver;

        /** 测试兼容构造（阶段五 5.3）：不传 ConfigService 时用默认值。 */
    public TripItemAppService(TripRepository tripRepository,
                              TripDayRepository tripDayRepository,
                              TripItemRepository tripItemRepository,
                              ValidationJobRepository validationJobRepository,
                              TripAppService tripAppService,
                              ItemResolver itemResolver) {
        this(tripRepository, tripDayRepository, tripItemRepository, validationJobRepository, tripAppService, itemResolver, null);
    }

@Autowired
public TripItemAppService(TripRepository tripRepository,
                              TripDayRepository tripDayRepository,
                              TripItemRepository tripItemRepository,
                              ValidationJobRepository validationJobRepository,
                              TripAppService tripAppService,
                              ItemResolver itemResolver,
                            ConfigService configService) {
        this.tripRepository = tripRepository;
        this.tripDayRepository = tripDayRepository;
        this.tripItemRepository = tripItemRepository;
        this.validationJobRepository = validationJobRepository;
        this.tripAppService = tripAppService;
        // 2.7：由 Spring 注入真实实现（ScheduleEngineItemResolver），不再硬编码兜底
        this.itemResolver = itemResolver;
        this.configService = configService;
    }

    /**
     * 覆盖式保存行程项并可选锁定。返回更新后的行程投影。
     */
    @Transactional
    public TripDto updateItems(Long tripId, TripItemsUpdateReq req) {
        TripEntity trip = tripRepository.findById(tripId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "行程不存在: " + tripId));

        // 1. 有运行中任务时拒绝编辑
        if (validationJobRepository.existsByTripIdAndStatusIn(tripId, ACTIVE_JOB_STATUSES)) {
            throw new BizException(ErrorCode.CONFLICT, "行程存在运行中的校验任务，暂不可编辑");
        }

        // 2. 校验 days 覆盖全部天序，再按数组顺序补 orderNo，最后做重复与上限校验
        Map<Integer, TripItemsUpdateReq.DayInput> dayByNo = indexDays(req);
        validateDaysCoverage(trip, dayByNo);
        Map<Integer, List<TripItemsUpdateReq.ItemInput>> itemsByDayNo = groupItems(req, dayByNo);
        itemsByDayNo = fillMissingOrderNo(itemsByDayNo);
        validateItemLimits(itemsByDayNo);

        // 3. 固定预约项保护：删除 / 跨天移动 / 换序 / 同槽替换
        validateFixedBookings(tripId, itemsByDayNo);

        // 4. 重建 trip_day 与 trip_item（覆盖式）
        //    必须通过 trip.dayPlans 集合清空：该集合是 cascade=ALL + orphanRemoval，
        //    Hibernate 会级联删除 trip_item 与 trip_day。若绕开集合直接 deleteAll，
        //    集合里仍持有已删实体，提交时会因孤儿判定与已删记录冲突而报错。
        trip.getDayPlans().clear();
        tripDayRepository.flush();

        for (TripItemsUpdateReq.DayInput dayInput : sortDays(dayByNo)) {
            LocalTime dayStart = parseTime(dayInput.dayStartTime(), defaultDayStart());
            LocalDate date = trip.getStartDate().plusDays(dayInput.dayNo() - 1L);
            TripDayEntity day = new TripDayEntity(date, dayStart, dayInput.dayNo());

            List<TripItemsUpdateReq.ItemInput> items =
                    itemsByDayNo.getOrDefault(dayInput.dayNo(), List.of());
            for (TripItemsUpdateReq.ItemInput itemInput : items) {
                day.addItem(toEntity(itemInput));
            }
            trip.addDayPlan(day);
        }

        // 5. 锁定
        if (Boolean.TRUE.equals(req.lock()) && STATUS_DRAFT.equals(trip.getStatus())) {
            trip.setStatus(STATUS_READY);
            log.info("Trip locked id={} status DRAFT -> READY", tripId);
        }

        tripRepository.saveAndFlush(trip);
        log.info("Trip items saved id={}, days={}, items={}", tripId, dayByNo.size(), req.items().size());

        return tripAppService.get(tripId, true);
    }

    // ---------------------------------------------------------------- 校验

    private Map<Integer, TripItemsUpdateReq.DayInput> indexDays(TripItemsUpdateReq req) {
        Map<Integer, TripItemsUpdateReq.DayInput> map = new HashMap<>();
        for (TripItemsUpdateReq.DayInput day : req.days()) {
            if (map.put(day.dayNo(), day) != null) {
                throw new BizException(ErrorCode.UNPROCESSABLE, "天序号重复: " + day.dayNo());
            }
        }
        return map;
    }

    private Map<Integer, List<TripItemsUpdateReq.ItemInput>> groupItems(
            TripItemsUpdateReq req, Map<Integer, TripItemsUpdateReq.DayInput> dayByNo) {
        Map<Integer, List<TripItemsUpdateReq.ItemInput>> grouped = new HashMap<>();
        for (TripItemsUpdateReq.ItemInput item : req.items()) {
            if (!dayByNo.containsKey(item.dayNo())) {
                throw new BizException(ErrorCode.UNPROCESSABLE,
                        "行程项所属天序号未在 days 中声明: " + item.dayNo());
            }
            grouped.computeIfAbsent(item.dayNo(), k -> new ArrayList<>()).add(item);
        }
        return grouped;
    }

    /**
     * 校验 days 覆盖行程的全部天序（1..trip.days），避免只提交子集导致
     * {@code trip.days=2} 但实际只剩 day2 的不一致。
     */
    private void validateDaysCoverage(TripEntity trip, Map<Integer, TripItemsUpdateReq.DayInput> dayByNo) {
        int totalDays = trip.getDays() == null ? dayByNo.size() : trip.getDays();
        for (int dayNo = 1; dayNo <= totalDays; dayNo++) {
            if (!dayByNo.containsKey(dayNo)) {
                throw new BizException(ErrorCode.UNPROCESSABLE,
                        "days 必须覆盖行程的全部 " + totalDays + " 天，缺少第 " + dayNo + " 天");
            }
        }
        for (Integer dayNo : dayByNo.keySet()) {
            if (dayNo > totalDays) {
                throw new BizException(ErrorCode.UNPROCESSABLE,
                        "天序号超出行程天数 " + totalDays + ": " + dayNo);
            }
        }
    }

    /**
     * 契约：{@code TripItemInput.orderNo} 可选，缺省时服务端按 items 数组顺序赋值。
     *
     * <p>补号必须在重复校验与落库之前，否则 {@code null} 会同时引发「重复序号」误报
     * 与 {@code order_no NOT NULL} 的 500。已显式给出的序号保持原值，缺省项按出现顺序
     * 依次取当天最小可用序号。
     */
    private Map<Integer, List<TripItemsUpdateReq.ItemInput>> fillMissingOrderNo(
            Map<Integer, List<TripItemsUpdateReq.ItemInput>> itemsByDayNo) {
        Map<Integer, List<TripItemsUpdateReq.ItemInput>> result = new LinkedHashMap<>();
        for (Map.Entry<Integer, List<TripItemsUpdateReq.ItemInput>> entry : itemsByDayNo.entrySet()) {
            List<TripItemsUpdateReq.ItemInput> items = entry.getValue();
            Set<Integer> used = new HashSet<>();
            for (TripItemsUpdateReq.ItemInput item : items) {
                if (item.orderNo() != null) {
                    used.add(item.orderNo());
                }
            }
            int next = 1;
            List<TripItemsUpdateReq.ItemInput> filled = new ArrayList<>(items.size());
            for (TripItemsUpdateReq.ItemInput item : items) {
                if (item.orderNo() != null) {
                    filled.add(item);
                    continue;
                }
                while (used.contains(next)) {
                    next++;
                }
                used.add(next);
                filled.add(withOrderNo(item, next));
                next++;
            }
            result.put(entry.getKey(), filled);
        }
        return result;
    }

    private static TripItemsUpdateReq.ItemInput withOrderNo(TripItemsUpdateReq.ItemInput src, int orderNo) {
        return new TripItemsUpdateReq.ItemInput(
                src.dayNo(), orderNo, src.amapPoiId(), src.poiName(), src.lng(), src.lat(),
                src.requestedStartTime(), src.declaredCommuteMin(), src.transportMode(),
                src.fixedBooking(), src.mustVisit());
    }

    private void validateItemLimits(Map<Integer, List<TripItemsUpdateReq.ItemInput>> itemsByDayNo) {
        for (Map.Entry<Integer, List<TripItemsUpdateReq.ItemInput>> entry : itemsByDayNo.entrySet()) {
            List<TripItemsUpdateReq.ItemInput> items = entry.getValue();
            int maxItemsPerDay = maxItemsPerDay();
            if (items.size() > maxItemsPerDay) {
                throw new BizException(ErrorCode.UNPROCESSABLE,
                        "第 " + entry.getKey() + " 天超过 " + maxItemsPerDay + " 项");
            }
            // 当天 orderNo 不得重复（补号后已无 null）
            long distinct = items.stream().map(TripItemsUpdateReq.ItemInput::orderNo).distinct().count();
            if (distinct != items.size()) {
                throw new BizException(ErrorCode.UNPROCESSABLE,
                        "第 " + entry.getKey() + " 天存在重复的当天序号");
            }
        }
    }

    /**
     * 固定预约项保护：原行程中 {@code fixedBooking=true} 的项必须仍在原天、原序号，
     * 且<b>仍是同一个 POI</b>（防止同槽替换为其他地点绕过约束）。
     */
    private void validateFixedBookings(Long tripId,
                                       Map<Integer, List<TripItemsUpdateReq.ItemInput>> itemsByDayNo) {
        List<TripDayEntity> oldDays = tripDayRepository.findByTripIdOrderByOrderNoAsc(tripId);
        if (oldDays.isEmpty()) {
            return;
        }

        Map<String, TripItemEntity> oldFixed = new HashMap<>();
        for (TripDayEntity day : oldDays) {
            for (TripItemEntity item : tripItemRepository.findByDayIdOrderByOrderNoAsc(day.getId())) {
                if (Boolean.TRUE.equals(item.getFixedBooking())) {
                    oldFixed.put(day.getOrderNo() + "#" + item.getOrderNo(), item);
                }
            }
        }
        if (oldFixed.isEmpty()) {
            return;
        }

        Map<String, TripItemsUpdateReq.ItemInput> newItems = new HashMap<>();
        for (Map.Entry<Integer, List<TripItemsUpdateReq.ItemInput>> entry : itemsByDayNo.entrySet()) {
            for (TripItemsUpdateReq.ItemInput item : entry.getValue()) {
                newItems.put(entry.getKey() + "#" + item.orderNo(), item);
            }
        }

        for (Map.Entry<String, TripItemEntity> entry : oldFixed.entrySet()) {
            TripItemsUpdateReq.ItemInput matched = newItems.get(entry.getKey());
            if (matched == null) {
                throw new BizException(ErrorCode.UNPROCESSABLE,
                        "固定预约项不可删除、跨天移动或换序: " + entry.getValue().getPoiNameSnapshot());
            }
            if (!Boolean.TRUE.equals(matched.fixedBooking())) {
                throw new BizException(ErrorCode.UNPROCESSABLE,
                        "固定预约项标记不可取消: " + entry.getValue().getPoiNameSnapshot());
            }
            // 同槽替换：原天原序号的固定项必须仍是同一个 POI，防止换地点绕过约束
            if (!samePoi(entry.getValue(), matched)) {
                throw new BizException(ErrorCode.UNPROCESSABLE,
                        "固定预约项不可替换为其他地点: " + entry.getValue().getPoiNameSnapshot()
                                + " -> " + matched.poiName());
            }
        }
    }

    /**
     * 判定行程项是否指向同一 POI：优先比较高德 POI ID，缺失时退化为名称比较。
     */
    private static boolean samePoi(TripItemEntity oldItem, TripItemsUpdateReq.ItemInput newItem) {
        String oldAmapId = blankToNull(oldItem.getAmapPoiId());
        String newAmapId = blankToNull(newItem.amapPoiId());
        if (oldAmapId != null && newAmapId != null) {
            return oldAmapId.equals(newAmapId);
        }
        String oldName = oldItem.getPoiNameSnapshot() == null ? "" : oldItem.getPoiNameSnapshot().trim();
        String newName = newItem.poiName() == null ? "" : newItem.poiName().trim();
        return !oldName.isEmpty() && oldName.equals(newName);
    }

    // ---------------------------------------------------------------- 装配

    private List<TripItemsUpdateReq.DayInput> sortDays(Map<Integer, TripItemsUpdateReq.DayInput> dayByNo) {
        return dayByNo.values().stream()
                .sorted(Comparator.comparing(TripItemsUpdateReq.DayInput::dayNo))
                .toList();
    }

    private TripItemEntity toEntity(TripItemsUpdateReq.ItemInput input) {
        TripItemEntity item = new TripItemEntity();
        item.setOrderNo(input.orderNo());
        item.setAmapPoiId(blankToNull(input.amapPoiId()));
        item.setPoiNameSnapshot(input.poiName().trim());
        item.setLngSnapshot(toDecimal(input.lng()));
        item.setLatSnapshot(toDecimal(input.lat()));
        item.setRequestedStartTime(parseTime(input.requestedStartTime(), null));
        item.setDeclaredCommuteMin(input.declaredCommuteMin());
        item.setTransportMode(blankToNull(input.transportMode()));
        item.setFixedBooking(Boolean.TRUE.equals(input.fixedBooking()));
        item.setMustVisit(Boolean.TRUE.equals(input.mustVisit()));
        // 解析字段由 ItemResolver 统一补齐（2.7 换成 ScheduleEngine 实现）
        itemResolver.resolve(item);
        return item;
    }

    /** 无参构造不会初始化 NOT NULL 的默认值，统一在此兜底。 */
    static void applyDefaults(TripItemEntity item) {
        if (item.getBufferMin() == null) {
            item.setBufferMin(ItemResolver.DEFAULT_BUFFER_MIN);
        }
        if (item.getFixedBooking() == null) {
            item.setFixedBooking(Boolean.FALSE);
        }
        if (item.getMustVisit() == null) {
            item.setMustVisit(Boolean.FALSE);
        }
        if (item.getRulesetVersion() == null) {
            item.setRulesetVersion(RULESET_VERSION);
        }
    }

    // ---------------------------------------------------------------- 工具

    private static LocalTime parseTime(String raw, LocalTime defaultValue) {
        if (raw == null || raw.isBlank()) {
            return defaultValue;
        }
        String normalized = raw.length() == 5 ? raw : raw.substring(0, 5);
        return LocalTime.parse(normalized, HH_MM);
    }

    private static BigDecimal toDecimal(Double value) {
        return value == null ? null : BigDecimal.valueOf(value);
    }

    private static String blankToNull(String value) {
        return Objects.isNull(value) || value.isBlank() ? null : value.trim();
    }
    /** 当前生效的默认开始时刻（热生效，来自 scheduling.default-day-start）。 */
    private LocalTime defaultDayStart() {
        if (configService == null) {
            return DEFAULT_DAY_START_TIME;
        }
        try {
            return LocalTime.parse(configService.effective().defaultDayStart());
        } catch (RuntimeException ex) {
            return DEFAULT_DAY_START_TIME;
        }
    }

}