package com.journey.application;

import com.journey.api.dto.OpenPeriodSnapshotDto;
import com.journey.api.dto.OriginDto;
import com.journey.api.dto.TripCreateReq;
import com.journey.api.dto.TripDayDto;
import com.journey.api.dto.TripDto;
import com.journey.api.dto.TripItemDto;
import com.journey.api.error.BizException;
import com.journey.api.error.ErrorCode;
import com.journey.infra.entity.TripDayEntity;
import com.journey.infra.entity.TripEntity;
import com.journey.infra.entity.TripItemEntity;
import com.journey.infra.repository.TripDayRepository;
import com.journey.infra.repository.TripItemRepository;
import com.journey.infra.repository.TripRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 行程应用服务：创建与查询。
 *
 * <p>职责边界（《编码实施计划》§3.4 T1.6）：
 * 单城市 / 天数 / 日期窗口 / 预算区间 / 标签数量等<b>业务约束</b>在此判定，
 * 不满足抛 42201；单字段格式由 DTO 上的 Bean Validation 校验，走 40001。
 *
 * <p><b>读取装配策略</b>：不使用 JPA 集合抓取。Hibernate 禁止同时 fetch 两个 List
 * 集合（{@code MultipleBagFetchException}），因此 {@link #get} 分三步查询
 * （trip → trip_day → trip_item）后手工组装 DTO，语义最稳定。
 */
@Service
public class TripAppService {

    private static final Logger log = LoggerFactory.getLogger(TripAppService.class);

    /** 业务时区：数据库与对外输出统一按 Asia/Shanghai 解释。 */
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Shanghai");

    /** 开始日期允许的最远天数：今天起 +90 天内。 */
    private static final int MAX_START_DATE_OFFSET_DAYS = 90;

    /** 默认交通方式。 */
    private static final String DEFAULT_TRANSPORT_MODE = "TRANSIT";

    /** 新建行程默认状态。 */
    private static final String STATUS_DRAFT = "DRAFT";

    /** 每天默认起始时刻。 */
    private static final LocalTime DEFAULT_DAY_START_TIME = LocalTime.of(9, 0);

    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("HH:mm:ss");

    /** 时钟：生产用系统时钟；测试可注入固定时钟以消除「今天」随时间漂移。 */
    private final java.time.Clock clock;

    private static final TypeReference<List<String>> STRING_LIST = new TypeReference<>() {
    };

    private final TripRepository tripRepository;
    private final TripDayRepository tripDayRepository;
    private final TripItemRepository tripItemRepository;
    private final ObjectMapper objectMapper;

    @org.springframework.beans.factory.annotation.Autowired
    public TripAppService(TripRepository tripRepository,
                          TripDayRepository tripDayRepository,
                          TripItemRepository tripItemRepository,
                          ObjectMapper objectMapper,
                          org.springframework.beans.factory.ObjectProvider<java.time.Clock> clockProvider) {
        this(tripRepository, tripDayRepository, tripItemRepository, objectMapper,
                clockProvider.getIfAvailable(() -> java.time.Clock.system(BUSINESS_ZONE)));
    }

    /** 供测试注入固定时钟（例如把「今天」固定到样本数据所在的日期）。 */
    public TripAppService(TripRepository tripRepository,
                          TripDayRepository tripDayRepository,
                          TripItemRepository tripItemRepository,
                          ObjectMapper objectMapper,
                          java.time.Clock clock) {
        this.tripRepository = tripRepository;
        this.tripDayRepository = tripDayRepository;
        this.tripItemRepository = tripItemRepository;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    /**
     * 创建行程并生成初始 trip_day 记录，返回 DRAFT 状态的行程投影。
     */
    @Transactional
    public TripDto create(TripCreateReq req) {
        validateBusinessRules(req);

        List<String> tags = req.tags() == null ? List.of() : req.tags();
        String transportMode = isBlank(req.transportMode()) ? DEFAULT_TRANSPORT_MODE : req.transportMode();

        TripEntity trip = new TripEntity();
        trip.setDestination(req.destinationCity().trim());
        trip.setStartDate(req.startDate());
        trip.setDays(req.days());
        trip.setPace(req.pace());
        trip.setBudgetMin(req.budgetMin());
        trip.setBudgetMax(req.budgetMax());
        trip.setTags(writeJson(tags));
        trip.setOrigin(req.origin() == null ? null : writeJson(req.origin()));
        trip.setTransportMode(transportMode);
        trip.setStatus(STATUS_DRAFT);
        trip.setCreatedAt(LocalDateTime.now(BUSINESS_ZONE));

        for (int dayNo = 1; dayNo <= req.days(); dayNo++) {
            LocalDate date = req.startDate().plusDays(dayNo - 1L);
            trip.addDayPlan(new TripDayEntity(date, DEFAULT_DAY_START_TIME, dayNo));
        }

        TripEntity saved = tripRepository.save(trip);
        log.info("Trip created id={}, destination={}, days={}",
                saved.getId(), saved.getDestination(), saved.getDays());

        // 刚保存的实体在事务内，dayPlans 已在内存中，无需回查
        return toDto(saved, saved.getDayPlans(), Map.of(), true);
    }

    /**
     * 查询行程详情。不存在抛 40401。
     *
     * <p>分步查询：trip → trip_day → trip_item，再按 dayId 分组装配。
     *
     * @param includeItems 是否返回每天的项目列表，默认 true
     */
    @Transactional(readOnly = true)
    public TripDto get(Long id, boolean includeItems) {
        TripEntity trip = tripRepository.findById(id)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "行程不存在: " + id));

        List<TripDayEntity> days = tripDayRepository.findByTripIdOrderByOrderNoAsc(id);

        Map<Long, List<TripItemEntity>> itemsByDay = Map.of();
        if (includeItems && !days.isEmpty()) {
            List<Long> dayIds = days.stream().map(TripDayEntity::getId).toList();
            itemsByDay = new LinkedHashMap<>();
            for (TripItemEntity item : tripItemRepository
                    .findByDayIdInOrderByDayIdAscOrderNoAsc(dayIds)) {
                itemsByDay.computeIfAbsent(item.getDay().getId(), k -> new ArrayList<>()).add(item);
            }
        }

        return toDto(trip, days, itemsByDay, includeItems);
    }

    /**
     * 业务约束判定，违反时抛 42201。
     */
    private void validateBusinessRules(TripCreateReq req) {
        LocalDate today = LocalDate.now(clock);
        LocalDate startDate = req.startDate();
        if (startDate.isBefore(today)) {
            throw new BizException(ErrorCode.UNPROCESSABLE, "开始日期不得早于今天");
        }
        if (startDate.isAfter(today.plusDays(MAX_START_DATE_OFFSET_DAYS))) {
            throw new BizException(ErrorCode.UNPROCESSABLE,
                    "开始日期不得超过今天起 " + MAX_START_DATE_OFFSET_DAYS + " 天");
        }
        if (req.budgetMin() > req.budgetMax()) {
            throw new BizException(ErrorCode.UNPROCESSABLE, "预算下限不得大于预算上限");
        }
    }

    private TripDto toDto(TripEntity trip,
                          List<TripDayEntity> days,
                          Map<Long, List<TripItemEntity>> itemsByDay,
                          boolean includeItems) {
        List<TripDayDto> dayPlans = new ArrayList<>(days.size());
        for (TripDayEntity day : days) {
            List<TripItemDto> items = includeItems
                    ? itemsByDay.getOrDefault(day.getId(), List.of()).stream()
                            .map(this::toItemDto).toList()
                    : List.of();
            dayPlans.add(new TripDayDto(
                    day.getId(),
                    day.getDate(),
                    formatTime(day.getDayStartTime()),
                    day.getOrderNo(),
                    items));
        }

        return new TripDto(
                trip.getId(),
                trip.getDestination(),
                trip.getStartDate(),
                trip.getDays(),
                trip.getPace(),
                trip.getBudgetMin(),
                trip.getBudgetMax(),
                readStringList(trip.getTags()),
                readOrigin(trip.getOrigin()),
                trip.getTransportMode(),
                trip.getStatus(),
                toOffsetDateTime(trip.getCreatedAt()),
                dayPlans);
    }

    private TripItemDto toItemDto(TripItemEntity item) {
        return new TripItemDto(
                item.getId(),
                item.getOrderNo(),
                item.getAmapPoiId(),
                item.getPoiNameSnapshot(),
                item.getLngSnapshot() == null ? null : item.getLngSnapshot().doubleValue(),
                item.getLatSnapshot() == null ? null : item.getLatSnapshot().doubleValue(),
                item.getCategoryRuleId(),
                item.getDurationMin(),
                item.getDurationSource(),
                item.getEnvironment(),
                formatTime(item.getRequestedStartTime()),
                formatTime(item.getEarliestStartTime()),
                formatTime(item.getComputedStartTime()),
                formatTime(item.getComputedEndTime()),
                item.getCommuteMin(),
                item.getBufferMin(),
                item.getDeclaredCommuteMin(),
                item.getTransportMode(),
                readOpenPeriodSnapshot(item.getOpenPeriodSnapshot()),
                item.getPoiSource(),
                item.getPoiFetchedAt(),
                item.getFixedBooking(),
                item.getMustVisit(),
                item.getRulesetVersion());
    }

    /** 库中 DATETIME 为本地墙钟时间，对外按业务时区补上偏移。 */
    private static OffsetDateTime toOffsetDateTime(LocalDateTime dateTime) {
        return dateTime == null ? null : dateTime.atZone(BUSINESS_ZONE).toOffsetDateTime();
    }

    private static String formatTime(LocalTime time) {
        return time == null ? null : time.format(TIME_FORMATTER);
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JacksonException ex) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, "行程内容序列化失败");
        }
    }

    private List<String> readStringList(String json) {
        if (isBlank(json)) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, STRING_LIST);
        } catch (JacksonException ex) {
            log.warn("Unable to parse tags json: {}", json);
            return List.of();
        }
    }

    private OriginDto readOrigin(String json) {
        if (isBlank(json)) {
            return null;
        }
        try {
            return objectMapper.readValue(json, OriginDto.class);
        } catch (JacksonException ex) {
            log.warn("Unable to parse origin json: {}", json);
            return null;
        }
    }

    private OpenPeriodSnapshotDto readOpenPeriodSnapshot(String json) {
        if (isBlank(json)) {
            return null;
        }
        try {
            return objectMapper.readValue(json, OpenPeriodSnapshotDto.class);
        } catch (JacksonException ex) {
            log.warn("Unable to parse open_period_snapshot json: {}", json);
            return null;
        }
    }

    private static boolean isBlank(String value) {
        return Objects.isNull(value) || value.isBlank();
    }
}