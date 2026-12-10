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

    private static final Logger log = LoggerFactory.getLogger(TripItemAppService.class);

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

    /** 视为「运行中」的任务状态，用于 40901 判定。 */
    private static final Set<JobStatus> ACTIVE_JOB_STATUSES =
            EnumSet.of(JobStatus.QUEUED, JobStatus.RUNNING, JobStatus.PARTIAL);

    private final TripRepository tripRepository;
    private final TripDayRepository tripDayRepository;
    private final TripItemRepository tripItemRepository;
    private final ValidationJobRepository validationJobRepository;
    private final TripAppService tripAppService;
    private final ItemResolver itemResolver;

    public TripItemAppService(TripRepository tripRepository,
                              TripDayRepository tripDayRepository,
                              TripItemRepository tripItemRepository,
                              ValidationJobRepository validationJobRepository,
                              TripAppService tripAppService) {
        this.tripRepository = tripRepository;
        this.tripDayRepository = tripDayRepository;
        this.tripItemRepository = tripItemRepository;
        this.validationJobRepository = validationJobRepository;
        this.tripAppService = tripAppService;
        this.itemResolver = ItemResolver.fallback(FALLBACK_DURATION_MIN, FALLBACK_DURATION_SOURCE,
                FALLBACK_ENVIRONMENT, RULESET_VERSION);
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

        // 2. 校验 days / items 的编号一致性与每天上限
        Map<Integer, TripItemsUpdateReq.DayInput> dayByNo = indexDays(req);
        Map<Integer, List<TripItemsUpdateReq.ItemInput>> itemsByDayNo = groupItems(req, dayByNo);
        validateItemLimits(itemsByDayNo);

        // 3. 固定预约项保护：删除 / 跨天移动 / 换序
        validateFixedBookings(tripId, itemsByDayNo, dayByNo);

        // 4. 重建 trip_day 与 trip_item（覆盖式）
        List<TripDayEntity> existingDays = tripDayRepository.findByTripIdOrderByOrderNoAsc(tripId);
        deleteAllItems(existingDays);
        if (!existingDays.isEmpty()) {
            tripDayRepository.deleteAll(existingDays);
            tripDayRepository.flush();
        }

        for (TripItemsUpdateReq.DayInput dayInput : sortDays(dayByNo)) {
            LocalTime dayStart = parseTime(dayInput.dayStartTime(), DEFAULT_DAY_START_TIME);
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

    private void validateItemLimits(Map<Integer, List<TripItemsUpdateReq.ItemInput>> itemsByDayNo) {
        for (Map.Entry<Integer, List<TripItemsUpdateReq.ItemInput>> entry : itemsByDayNo.entrySet()) {
            List<TripItemsUpdateReq.ItemInput> items = entry.getValue();
            if (items.size() > MAX_ITEMS_PER_DAY) {
                throw new BizException(ErrorCode.UNPROCESSABLE,
                        "第 " + entry.getKey() + " 天超过 " + MAX_ITEMS_PER_DAY + " 项");
            }
            // 当天 orderNo 不得重复
            long distinct = items.stream().map(TripItemsUpdateReq.ItemInput::orderNo).distinct().count();
            if (distinct != items.size()) {
                throw new BizException(ErrorCode.UNPROCESSABLE,
                        "第 " + entry.getKey() + " 天存在重复的当天序号");
            }
        }
    }

    /**
     * 固定预约项保护：原行程中 {@code fixedBooking=true} 的项必须仍在原天、原序号。
     */
    private void validateFixedBookings(Long tripId,
                                       Map<Integer, List<TripItemsUpdateReq.ItemInput>> itemsByDayNo,
                                       Map<Integer, TripItemsUpdateReq.DayInput> dayByNo) {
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
        }
    }

    // ---------------------------------------------------------------- 装配

    private List<TripItemsUpdateReq.DayInput> sortDays(Map<Integer, TripItemsUpdateReq.DayInput> dayByNo) {
        return dayByNo.values().stream()
                .sorted(Comparator.comparing(TripItemsUpdateReq.DayInput::dayNo))
                .toList();
    }

    private void deleteAllItems(List<TripDayEntity> days) {
        if (days.isEmpty()) {
            return;
        }
        List<Long> dayIds = days.stream().map(TripDayEntity::getId).toList();
        List<TripItemEntity> items = tripItemRepository
                .findByDayIdInOrderByDayIdAscOrderNoAsc(dayIds);
        if (!items.isEmpty()) {
            tripItemRepository.deleteAll(items);
            tripItemRepository.flush();
        }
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
}