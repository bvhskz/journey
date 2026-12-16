package com.journey.application;

import com.journey.api.dto.JobAcceptedDto;
import com.journey.api.dto.JobStatusDto;
import com.journey.api.error.BizException;
import com.journey.api.error.ErrorCode;
import com.journey.domain.enums.JobStatus;
import com.journey.domain.enums.JobType;
import com.journey.infra.entity.TripDayEntity;
import com.journey.infra.entity.TripEntity;
import com.journey.infra.entity.TripItemEntity;
import com.journey.infra.entity.ValidationJobEntity;
import com.journey.infra.entity.ValidationRunEntity;
import com.journey.infra.repository.TripDayRepository;
import com.journey.infra.repository.TripItemRepository;
import com.journey.infra.repository.TripRepository;
import com.journey.infra.repository.ValidationJobRepository;
import com.journey.infra.repository.ValidationRunRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 校验任务链服务：提交、幂等、轮询。
 *
 * <p><b>任务链</b>：
 * <pre>
 * POST /validate
 *   → 建 validation_job（QUEUED, stage=DATA, progress=0），立即返回 202 + jobId
 *   → 交由 {@link ValidationJobRunner} 异步执行（跨 Bean 调用，{@code @Async} 生效）
 *
 * GET /validation-jobs/{jobId}
 *   → 返回 JobStatusDto，DONE 时带 runId，FAILED 时带 errorCode
 * </pre>
 *
 * <p><b>幂等</b>：同行程 + 同输入哈希在 10 秒内重复提交，返回已有 jobId；
 * {@code force=true} 跳过幂等。
 *
 * <p><b>冲突</b>：已有 QUEUED/RUNNING 任务时返回 40901。
 */
@Service
public class ValidationJobService {

    /** 阶段五 5.3：幂等窗等参数从配置读，支持 reload 后热生效。 */
    private final ConfigService configService;

    private static final Logger log = LoggerFactory.getLogger(ValidationJobService.class);

    static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Shanghai");

    /** 幂等窗口：10 秒。 */
    /** 默认幂等窗（秒）。实际值由 configService.idempotencyWindowSeconds() 提供。 */
    static final long DEFAULT_IDEMPOTENCY_WINDOW_SECONDS = 10;

    /** 当前幂等窗（秒），每次调用按当前配置取，支持热生效。 */
    private long idempotencyWindowSeconds() {
        return configService == null
                ? DEFAULT_IDEMPOTENCY_WINDOW_SECONDS
                : configService.idempotencyWindowSeconds();
    }

    private static final DateTimeFormatter HH_MM = DateTimeFormatter.ofPattern("HH:mm");

    /** 视为「运行中」的状态，用于 40901 判定。 */
    private static final Set<JobStatus> ACTIVE_STATUSES =
            EnumSet.of(JobStatus.QUEUED, JobStatus.RUNNING);

    private final TripRepository tripRepository;
    private final TripDayRepository tripDayRepository;
    private final TripItemRepository tripItemRepository;
    private final ValidationJobRepository jobRepository;
    private final ValidationRunRepository runRepository;
    private final ValidationJobRunner jobRunner;
    private final ValidationOrchestrator orchestrator;
    private final ObjectMapper objectMapper;

        /** 测试兼容构造（阶段五 5.3）：不传 ConfigService 时用默认值。 */
    public ValidationJobService(TripRepository tripRepository,
                                TripDayRepository tripDayRepository,
                                TripItemRepository tripItemRepository,
                                ValidationJobRepository jobRepository,
                                ValidationRunRepository runRepository,
                                ValidationJobRunner jobRunner,
                                ValidationOrchestrator orchestrator,
                                ObjectMapper objectMapper) {
        this(tripRepository, tripDayRepository, tripItemRepository, jobRepository, runRepository, jobRunner, orchestrator, objectMapper, null);
    }

@Autowired
public ValidationJobService(TripRepository tripRepository,
                                TripDayRepository tripDayRepository,
                                TripItemRepository tripItemRepository,
                                ValidationJobRepository jobRepository,
                                ValidationRunRepository runRepository,
                                ValidationJobRunner jobRunner,
                                ValidationOrchestrator orchestrator,
                                ObjectMapper objectMapper,
                            ConfigService configService) {
        this.tripRepository = tripRepository;
        this.tripDayRepository = tripDayRepository;
        this.tripItemRepository = tripItemRepository;
        this.jobRepository = jobRepository;
        this.runRepository = runRepository;
        this.jobRunner = jobRunner;
        this.orchestrator = orchestrator;
        this.objectMapper = objectMapper;
        this.configService = configService;
    }

    // ------------------------------------------------------------ 提交

    /**
     * 提交校验任务，立即返回 {@code {jobId}}；HTTP 状态由 Controller 置为 202。
     */
    @Transactional
    public JobAcceptedDto submit(Long tripId, Boolean force) {
        TripEntity trip = tripRepository.findById(tripId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "行程不存在: " + tripId));

        // 1. 无项目不进校验
        List<TripDayEntity> days = tripDayRepository.findByTripIdOrderByOrderNoAsc(tripId);
        if (countItems(days) == 0) {
            throw new BizException(ErrorCode.UNPROCESSABLE, "行程没有可校验的项目，请先添加行程项");
        }

        // 2. 输入哈希
        String snapshot = buildInputSnapshot(trip, days);
        String inputHash = sha256(snapshot);

        // 3. 幂等复用（force=true 跳过）
        //
        //    必须早于「运行中任务」判定：同一输入在 10 秒窗口内重复提交，即使上一次任务
        //    仍在 RUNNING，也应返回同一个 jobId 而不是 409。只有「不同输入」且已有
        //    运行中任务时才冲突。
        boolean forced = Boolean.TRUE.equals(force);
        if (!forced) {
            LocalDateTime since = LocalDateTime.now(BUSINESS_ZONE)
                    .minusSeconds(idempotencyWindowSeconds());
            ValidationJobEntity reusable = jobRepository
                    .findFirstByTripIdAndInputHashAndCreatedAtAfterOrderByIdDesc(tripId, inputHash, since)
                    .orElse(null);
            if (reusable != null) {
                log.info("Validation job reused id={} tripId={} (idempotent within {}s)",
                        reusable.getId(), tripId, idempotencyWindowSeconds());
                return new JobAcceptedDto(reusable.getId());
            }
        }

        // 4. 已有运行中任务且输入不同 → 40901
        if (jobRepository.existsByTripIdAndStatusIn(tripId, ACTIVE_STATUSES)) {
            throw new BizException(ErrorCode.CONFLICT, "该行程已有运行中的校验任务");
        }

        // 5. 建任务
        ValidationJobEntity saved = jobRepository.save(new ValidationJobEntity(
                tripId, JobType.VALIDATE, inputHash, LocalDateTime.now(BUSINESS_ZONE)));
        log.info("Validation job created id={} tripId={} forced={}", saved.getId(), tripId, forced);

        // 6. 事务提交后才启动异步执行：此刻 job 已落库，后台线程能读到；
        //    若直接在此调用，异步线程可能先于提交执行而查不到任务。
        Long jobId = saved.getId();
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    jobRunner.runAsync(jobId, snapshot);
                }
            });
        } else {
            jobRunner.runAsync(jobId, snapshot);
        }

        return new JobAcceptedDto(jobId);
    }

    // ------------------------------------------------------------ 轮询

    /**
     * 查询任务状态。不存在抛 40401。
     */
    @Transactional(readOnly = true)
    public JobStatusDto getJob(Long jobId) {
        ValidationJobEntity job = jobRepository.findById(jobId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "任务不存在: " + jobId));

        Long runId = null;
        if (job.getStatus() == JobStatus.DONE || job.getStatus() == JobStatus.PARTIAL) {
            runId = runRepository.findByJobId(jobId).map(ValidationRunEntity::getId).orElse(null);
        }

        return new JobStatusDto(
                job.getId(),
                job.getType(),
                job.getStage(),
                job.getStatus(),
                job.getProgress() == null ? 0 : job.getProgress(),
                runId,
                buildSummary(job, runId),
                job.getErrorCode());
    }

    /**
     * 任务摘要文案。
     *
     * <p>阶段四 4.3 起同一个接口也承载修正任务（{@code type=REPAIR}），
     * 文案必须按类型区分，否则修正任务在轮询里会显示成「校验完成」。
     */
    private String buildSummary(ValidationJobEntity job, Long runId) {
        boolean repair = job.getType() == JobType.REPAIR;
        String noun = repair ? "修正" : "校验";
        return switch (job.getStatus()) {
            case QUEUED -> "任务已排队";
            case RUNNING -> noun + "进行中（" + job.getStage() + "）";
            case DONE -> runId == null ? noun + "完成" : noun + "完成，runId=" + runId;
            case PARTIAL -> "部分阶段失败，结果可用";
            case FAILED -> noun + "失败" + (repair ? "" : "，未生成报告");
            case CANCELLED -> "任务已取消";
        };
    }

    // ------------------------------------------------------------ 工具

    private long countItems(List<TripDayEntity> days) {
        if (days.isEmpty()) {
            return 0;
        }
        List<Long> dayIds = days.stream().map(TripDayEntity::getId).toList();
        return tripItemRepository.countByDayIdIn(dayIds);
    }

    /**
     * 生成输入快照 JSON：trip 基本信息 + 每天 + 每项。
     *
     * <p>该结构同时用于 input_snapshot 落库与幂等哈希，字段稳定即可。
     */
    String buildInputSnapshot(TripEntity trip, List<TripDayEntity> days) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("tripId", trip.getId());
        root.put("destination", trip.getDestination());
        root.put("startDate", trip.getStartDate() == null ? null : trip.getStartDate().toString());
        root.put("days", trip.getDays());
        root.put("pace", trip.getPace());
        root.put("budgetMin", trip.getBudgetMin());
        root.put("budgetMax", trip.getBudgetMax());
        root.put("transportMode", trip.getTransportMode());
        root.put("status", trip.getStatus());
        root.put("rulesetVersion", orchestrator.rulesetVersion());
        // 2.7：trip 级补 origin / tags，供引擎计算通勤与 R4.1 偏好覆盖
        root.put("origin", readOrigin(trip.getOrigin()));
        root.put("tags", readStringList(trip.getTags()));

        List<Map<String, Object>> dayList = new ArrayList<>(days.size());
        for (TripDayEntity day : days) {
            Map<String, Object> dayNode = new LinkedHashMap<>();
            dayNode.put("dayNo", day.getOrderNo());
            dayNode.put("date", day.getDate() == null ? null : day.getDate().toString());
            dayNode.put("dayStartTime", day.getDayStartTime() == null ? null
                    : itemTimeText(day.getDayStartTime()));

            List<Map<String, Object>> itemList = new ArrayList<>();
            for (TripItemEntity item : tripItemRepository.findByDayIdOrderByOrderNoAsc(day.getId())) {
                Map<String, Object> itemNode = new LinkedHashMap<>();
                itemNode.put("itemId", item.getId());
                itemNode.put("orderNo", item.getOrderNo());
                itemNode.put("amapPoiId", item.getAmapPoiId());
                itemNode.put("poiName", item.getPoiNameSnapshot());
                // 2.7：补坐标与缓冲，引擎调度与 bbox 计算需要
                itemNode.put("lng", toDouble(item.getLngSnapshot()));
                itemNode.put("lat", toDouble(item.getLatSnapshot()));
                itemNode.put("categoryRuleId", item.getCategoryRuleId());
                itemNode.put("durationMin", item.getDurationMin());
                itemNode.put("durationSource", item.getDurationSource());
                itemNode.put("environment", item.getEnvironment());
                itemNode.put("environmentSource", item.getEnvironmentSource());
                itemNode.put("requestedStartTime", item.getRequestedStartTime() == null ? null
                        : itemTimeText(item.getRequestedStartTime()));
                itemNode.put("commuteMin", item.getCommuteMin());
                itemNode.put("bufferMin", item.getBufferMin());
                itemNode.put("declaredCommuteMin", item.getDeclaredCommuteMin());
                itemNode.put("transportMode", item.getTransportMode());
                itemNode.put("fixedBooking", item.getFixedBooking());
                itemNode.put("mustVisit", item.getMustVisit());
                itemNode.put("rulesetVersion", item.getRulesetVersion());
                itemList.add(itemNode);
            }
            dayNode.put("items", itemList);
            dayList.add(dayNode);
        }
        root.put("days", dayList);

        try {
            return objectMapper.writeValueAsString(root);
        } catch (JacksonException ex) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, "输入快照序列化失败");
        }
    }

    /**
     * 行程出发地（JSON 文本）转回对象；空值或解析失败返回 null。
     *
     * <p>trip.origin 在库中是 JSON 字符串，格式为 {@code {"name":..,"lng":..,"lat":..}}。
     */
    @SuppressWarnings("unchecked")
    private Map<String, Object> readOrigin(String originJson) {
        if (originJson == null || originJson.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(originJson, Map.class);
        } catch (JacksonException ex) {
            log.warn("Unable to parse trip origin: {}", originJson);
            return null;
        }
    }

    /** 行程标签（JSON 数组文本）转回列表；空值返回空列表。 */
    private List<String> readStringList(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<List<String>>() {
            });
        } catch (JacksonException ex) {
            log.warn("Unable to parse string list: {}", json);
            return List.of();
        }
    }

    /** 时间统一输出 HH:mm，与契约示例一致（引擎与前端均按分钟解析）。 */
    private static String itemTimeText(LocalTime time) {
        return time == null ? null : HH_MM.format(time);
    }

    private static Double toDouble(BigDecimal value) {
        return value == null ? null : value.doubleValue();
    }

    static String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(bytes);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 not available", ex);
        }
    }
}