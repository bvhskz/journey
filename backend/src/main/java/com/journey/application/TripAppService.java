package com.journey.application;

import com.journey.api.dto.OpenPeriodSnapshotDto;
import com.journey.api.dto.OriginDto;
import com.journey.api.dto.PreferencesOverrideDto;
import com.journey.api.dto.TripCreateReq;
import com.journey.api.dto.TripDayDto;
import com.journey.api.dto.TripDto;
import com.journey.api.dto.TripItemDto;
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
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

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
    /** 阶段五 5.3：默认开始时刻 / 交通方式从配置读。 */
    private final ConfigService configService;

    private static final Logger log = LoggerFactory.getLogger(TripAppService.class);

    /** 业务时区：数据库与对外输出统一按 Asia/Shanghai 解释。 */
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Shanghai");

    /** 开始日期允许的最远天数：今天起 +90 天内。 */
    private static final int MAX_START_DATE_OFFSET_DAYS = 90;

    /** 多城市/非法目的地分隔符：MVP 仅支持单城市。 */
    private static final Pattern MULTI_CITY_SEPARATOR =
            Pattern.compile("[、,，;；/|+＋&＆~～—–\\-\\s]+");

    /** 默认交通方式。 */
    private static final String DEFAULT_TRANSPORT_MODE = "TRANSIT";

    /** 新建行程默认状态。 */
    private static final String STATUS_DRAFT = "DRAFT";

    /** 每天默认起始时刻。 */
    private static final LocalTime DEFAULT_DAY_START_TIME = LocalTime.of(9, 0);

    /** 允许的节奏值（契约 Pace）。 */
    private static final Set<String> PACES = Set.of("EASY", "STANDARD", "COMPACT");

    /** 视为「运行中」的任务状态，用于写回偏好的 40901 判定。 */
    private static final Set<JobStatus> ACTIVE_JOB_STATUSES =
            EnumSet.of(JobStatus.QUEUED, JobStatus.RUNNING);

    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("HH:mm:ss");

    /** 时钟：生产用系统时钟；测试可注入固定时钟以消除「今天」随时间漂移。 */
    private final java.time.Clock clock;

    private static final TypeReference<List<String>> STRING_LIST = new TypeReference<>() {
    };

    private final TripRepository tripRepository;
    private final TripDayRepository tripDayRepository;
    private final TripItemRepository tripItemRepository;
    private final ObjectMapper objectMapper;
    private final ValidationJobRepository validationJobRepository;

    @org.springframework.beans.factory.annotation.Autowired
    public TripAppService(TripRepository tripRepository,
                          TripDayRepository tripDayRepository,
                          TripItemRepository tripItemRepository,
                          ObjectMapper objectMapper,
                          org.springframework.beans.factory.ObjectProvider<java.time.Clock> clockProvider,
                          ValidationJobRepository validationJobRepository,
                          ConfigService configService) {
        this(tripRepository, tripDayRepository, tripItemRepository, objectMapper,
                clockProvider.getIfAvailable(() -> java.time.Clock.system(BUSINESS_ZONE)),
                validationJobRepository, configService);
    }

    /** 测试兼容：不传 ConfigService 的 ObjectProvider 版。 */
    public TripAppService(TripRepository tripRepository,
                          TripDayRepository tripDayRepository,
                          TripItemRepository tripItemRepository,
                          ObjectMapper objectMapper,
                          org.springframework.beans.factory.ObjectProvider<java.time.Clock> clockProvider,
                          ValidationJobRepository validationJobRepository) {
        this(tripRepository, tripDayRepository, tripItemRepository, objectMapper,
                clockProvider.getIfAvailable(() -> java.time.Clock.system(BUSINESS_ZONE)),
                validationJobRepository, null);
    }

    /** 供测试注入固定时钟（例如把「今天」固定到样本数据所在的日期）。 */
    public TripAppService(TripRepository tripRepository,
                          TripDayRepository tripDayRepository,
                          TripItemRepository tripItemRepository,
                          ObjectMapper objectMapper,
                          java.time.Clock clock) {
        this(tripRepository, tripDayRepository, tripItemRepository, objectMapper, clock, null, null);
    }

    /** 测试兼容构造：固定时钟 + job 仓储（不传 ConfigService）。 */
    public TripAppService(TripRepository tripRepository,
                          TripDayRepository tripDayRepository,
                          TripItemRepository tripItemRepository,
                          ObjectMapper objectMapper,
                          java.time.Clock clock,
                          ValidationJobRepository validationJobRepository) {
        this(tripRepository, tripDayRepository, tripItemRepository, objectMapper, clock,
                validationJobRepository, null);
    }

    /** 供写回偏好测试注入 job 仓储。 */
    public TripAppService(TripRepository tripRepository,
                          TripDayRepository tripDayRepository,
                          TripItemRepository tripItemRepository,
                          ObjectMapper objectMapper,
                          java.time.Clock clock,
                          ValidationJobRepository validationJobRepository,
                          ConfigService configService) {
        this.tripRepository = tripRepository;
        this.tripDayRepository = tripDayRepository;
        this.tripItemRepository = tripItemRepository;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.validationJobRepository = validationJobRepository;
        this.configService = configService;
    }

    /**
     * 创建行程并生成初始 trip_day 记录，返回 DRAFT 状态的行程投影。
     */
    @Transactional
    public TripDto create(TripCreateReq req) {
        validateBusinessRules(req);

        List<String> tags = req.tags() == null ? List.of() : req.tags();
        String transportMode = isBlank(req.transportMode()) ? defaultTransportMode() : req.transportMode();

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
            trip.addDayPlan(new TripDayEntity(date, defaultDayStart(), dayNo));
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
     * 写回已确认偏好（契约 v3.2 {@code PUT /api/trips/{id}/preferences}）。
     *
     * <p>仅 DRAFT 可更新；运行中的校验/修正任务或非 DRAFT 返回 40901。
     * 只更新请求中给出的字段；预算区间与标签约束违反返回 42201。
     */
    @Transactional
    public TripDto updatePreferences(Long id, PreferencesOverrideDto req) {
        TripEntity trip = tripRepository.findById(id)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "行程不存在: " + id));

        if (validationJobRepository != null
                && validationJobRepository.existsByTripIdAndStatusIn(id, ACTIVE_JOB_STATUSES)) {
            throw new BizException(ErrorCode.CONFLICT, "行程存在运行中的校验任务，暂不可修改偏好");
        }
        if (!STATUS_DRAFT.equals(trip.getStatus())) {
            throw new BizException(ErrorCode.CONFLICT, "仅草稿状态可修改偏好");
        }

        String pace = trip.getPace();
        if (req.pace() != null) {
            String candidate = req.pace().trim().toUpperCase(Locale.ROOT);
            if (!PACES.contains(candidate)) {
                throw new BizException(ErrorCode.UNPROCESSABLE,
                        "节奏只能是 EASY / STANDARD / COMPACT");
            }
            pace = candidate;
        }

        Integer budgetMin = req.budgetMin() == null ? trip.getBudgetMin() : req.budgetMin();
        Integer budgetMax = req.budgetMax() == null ? trip.getBudgetMax() : req.budgetMax();
        if (budgetMin == null || budgetMax == null
                || budgetMin < 0 || budgetMax > 5000 || budgetMin > budgetMax) {
            throw new BizException(ErrorCode.UNPROCESSABLE, "预算区间不合法");
        }

        List<String> tags = readStringList(trip.getTags());
        if (req.tags() != null) {
            tags = normalizeTags(req.tags());
        }

        trip.setPace(pace);
        trip.setBudgetMin(budgetMin);
        trip.setBudgetMax(budgetMax);
        trip.setTags(writeJson(tags));
        tripRepository.save(trip);

        log.info("Trip preferences updated id={}, pace={}, budget={}-{}, tags={}",
                id, pace, budgetMin, budgetMax, tags.size());
        return get(id, true);
    }

    /** 标签回写校验：最多 5 个、非空且单个 ≤32 字；空数组表示清空。 */
    private static List<String> normalizeTags(List<String> raw) {
        if (raw.size() > 5) {
            throw new BizException(ErrorCode.UNPROCESSABLE, "偏好标签最多 5 个");
        }
        List<String> result = new ArrayList<>(raw.size());
        for (String tag : raw) {
            if (tag == null || tag.isBlank()) {
                throw new BizException(ErrorCode.UNPROCESSABLE, "偏好标签不能为空");
            }
            String trimmed = tag.trim();
            if (trimmed.length() > 32) {
                throw new BizException(ErrorCode.UNPROCESSABLE, "单个偏好标签不得超过 32 字");
            }
            result.add(trimmed);
        }
        return List.copyOf(result);
    }

    /**
     * 业务约束判定，违反时抛 42201。
     */
    private void validateBusinessRules(TripCreateReq req) {
        if (MULTI_CITY_SEPARATOR.matcher(req.destinationCity().trim()).find()) {
            throw new BizException(ErrorCode.UNPROCESSABLE, "目的地仅支持单城市，请只填写一个城市");
        }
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
    /** 当前生效的默认交通方式（热生效，来自 scheduling.transport-mode）。 */
    private String defaultTransportMode() {
        return configService == null ? DEFAULT_TRANSPORT_MODE : configService.defaultTransportMode();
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