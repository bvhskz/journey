package com.journey.application;

import com.journey.api.dto.FindingDto;
import com.journey.api.dto.ItemRefDto;
import com.journey.domain.enums.JobStage;
import com.journey.domain.validation.data.RuleDataProvider;
import com.journey.domain.validation.engine.DaySchedule;
import com.journey.domain.validation.engine.EngineConfig;
import com.journey.domain.validation.engine.ItemSchedule;
import com.journey.domain.validation.engine.ScheduleResult;
import com.journey.domain.validation.engine.ValidationEngine;
import com.journey.domain.validation.engine.ValidationResult;
import com.journey.domain.validation.model.Finding;
import com.journey.domain.validation.model.ItemRef;
import com.journey.domain.validation.model.PlanItem;
import com.journey.domain.validation.model.TripInput;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 真实规则引擎编排器：把 2.5 的 {@link ValidationEngine} 接到任务链上。
 *
 * <p>执行流程：
 * <pre>
 * 解析快照 → DATA(5%)  → 加载参考数据
 *          → LOCAL(40%) → 调度（类别匹配 + 时间轴）
 *          → NETWORK(75%) → 六条规则判定
 *          → 返回 ValidationOutcome，由 Runner 落库并置 DONE(100%)
 * </pre>
 *
 * <p><b>确定性</b>：同一输入 + 同一数据 + 同一配置，两次运行得到完全一致的
 * findings 顺序与内容；{@link #configHash()} 见 {@link #computeConfigHash()}。
 */
@Component
public class RuleSetOrchestrator implements ValidationOrchestrator {

    private static final Logger log = LoggerFactory.getLogger(RuleSetOrchestrator.class);

    /** 阶段进度节点，与 {@code ValidationJobRunner} 保持一致。 */
    static final int PROGRESS_DATA = 5;
    static final int PROGRESS_LOCAL = 40;
    static final int PROGRESS_NETWORK = 75;

    /** 通勤数据来源：B 的 2.6 commute_fixture.json（classpath:demo/）。 */
    static final String COMMUTE_SOURCE = "commute_fixture@b-2.6";

    /** 偏好标签来源：B 的 2.6 tag_mapping.json（classpath:demo/）。 */
    static final String TAGS_SOURCE = "tag_mapping@b-2.6";

    /** 知识库来源：V5 种子（B 的 2.2 CSV：poi_knowledge 15 条 / poi_open_period 108 行）。 */
    static final String KNOWLEDGE_VERSION = "poi_knowledge@b-2.2";

    private final SnapshotTripInputParser parser;
    private final RuleDataSnapshotSource dataSource;
    private final ObjectMapper objectMapper;
    /** 规则配置与哈希的单一来源（阶段三 3.4 §6），禁止在此另算哈希。 */
    private final ConfigService configService;
    /** 大模型来源标识写入 datasourceVersions（只取模型名，不含 Key）。 */
    private final String llmModelId;
    private final ValidationEngine engine;

    public RuleSetOrchestrator(SnapshotTripInputParser parser,
                               RuleDataSnapshotSource dataSource,
                               ObjectMapper objectMapper,
                               ConfigService configService,
                               com.journey.domain.llm.LlmService llmService) {
        this.parser = parser;
        this.dataSource = dataSource;
        this.objectMapper = objectMapper;
        this.configService = configService;
        // 未配置 LLM 时写 none，避免审计误报「用了模型」
        this.llmModelId = (llmService == null || !llmService.available())
                ? "none" : llmService.modelId();
        this.engine = new ValidationEngine(configService.effective());
    }

    @Override
    public String rulesetVersion() {
        return configService.rulesetVersion();
    }

    @Override
    public String configHash() {
        return configService.configHash();
    }

    // ------------------------------------------------------------ 主流程

    @Override
    public ValidationOutcome validate(String snapshot, StageSink sink) {
        StageSink stages = sink == null ? StageSink.NOOP : sink;

        // DATA：解析输入快照（只解析一次，报告快照复用同一对象）
        stages.advance(JobStage.DATA, PROGRESS_DATA);
        TripInput trip = parser.parse(snapshot);

        // LOCAL：一次性加载参考数据快照（此后规则不再访问数据库）
        stages.advance(JobStage.LOCAL, PROGRESS_LOCAL);
        RuleDataProvider scoped = dataSource.snapshotProvider();
        ValidationResult result = engine.validate(trip, scoped);

        // NETWORK：规则判定（本地规则在 engine.validate 内同步完成）
        stages.advance(JobStage.NETWORK, PROGRESS_NETWORK);

        List<FindingDto> findings = new ArrayList<>(result.findings().size());
        for (Finding finding : result.findings()) {
            findings.add(toDto(finding));
        }

        log.info("RuleSet orchestration finished: days={}, findings={}",
                result.schedule().days().size(), findings.size());

        return new ValidationOutcome(
                findings,
                buildReportSnapshot(trip, result.schedule()),
                buildDatasourceVersions());
    }

    // ------------------------------------------------------------ Finding 映射

    /**
     * 领域 {@link Finding} → 契约 {@link FindingDto}。
     *
     * <p><b>itemRef 语义（契约 v2.0.1）</b>：trip 级保持 {@code null}；
     * 日级 {@code orderNo=0} 原样保留，不能误判为 trip 级。
     */
    private FindingDto toDto(Finding finding) {
        ItemRef ref = finding.itemRef();
        ItemRefDto refDto = ref == null ? null : new ItemRefDto(ref.dayNo(), ref.orderNo());
        return new FindingDto(
                refDto,
                finding.ruleCode(),
                finding.ruleVersion(),
                finding.level(),
                finding.evidence(),
                finding.suggestion(),
                finding.penalty(),
                finding.capped(),
                finding.durationSource());
    }

    // ------------------------------------------------------------ 报告快照

    /**
     * 生成 {@code report_snapshot}，结构由 2.7 冻结、供 C 的 2.8 只读消费。
     *
     * <pre>
     * {"days":[{"dayNo","date","dayStartTime","daySpanMin","bbox","items":[...]}]}
     * </pre>
     *
     * <p>路径失败时 {@code earliest/computed} 为 null；{@code bbox} 在无坐标时为 null。
     */
    Map<String, Object> buildReportSnapshot(TripInput trip, ScheduleResult schedule) {
        List<Map<String, Object>> days = new ArrayList<>(schedule.days().size());
        for (DaySchedule daySchedule : schedule.days()) {
            Map<String, Object> dayNode = new LinkedHashMap<>();
            dayNode.put("dayNo", daySchedule.day().dayNo());
            dayNode.put("date", daySchedule.day().date() == null
                    ? null : daySchedule.day().date().toString());
            dayNode.put("dayStartTime", daySchedule.day().dayStartTime() == null
                    ? null : daySchedule.day().dayStartTime().toString());
            dayNode.put("daySpanMin", daySchedule.daySpanMin());
            dayNode.put("bbox", buildBbox(daySchedule.items()));

            List<Map<String, Object>> items = new ArrayList<>(daySchedule.items().size());
            for (ItemSchedule itemSchedule : daySchedule.items()) {
                items.add(buildItemNode(itemSchedule));
            }
            dayNode.put("items", items);
            days.add(dayNode);
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("days", days);
        return root;
    }

    private Map<String, Object> buildItemNode(ItemSchedule schedule) {
        PlanItem item = schedule.item();
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("orderNo", item.orderNo());
        node.put("itemId", item.itemId());
        node.put("poiName", item.poiName());
        node.put("amapPoiId", item.amapPoiId());
        node.put("lng", item.lng());
        node.put("lat", item.lat());
        node.put("categoryRuleKey", schedule.category() == null ? null : schedule.category().ruleKey());
        node.put("durationMin", schedule.category() == null
                ? item.durationMin() : schedule.category().durationMin());
        node.put("durationSource", schedule.category() == null
                ? item.durationSource() : schedule.category().durationSource());
        node.put("environment", schedule.category() == null
                ? item.environment() : schedule.category().environment());
        node.put("requestedStartTime", item.requestedStartTime() == null
                ? null : item.requestedStartTime().toString());
        // 路径失败时 earliest/computed 均为 null
        node.put("earliestStartTime", schedule.earliestStartText());
        node.put("computedStartTime", schedule.plannedStartText());
        node.put("computedEndTime", schedule.endText());
        node.put("commuteMin", schedule.commuteMin());
        // 阶段三 §4：用户声明的通勤时长，供 R2.1 比对；无声明为 null
        node.put("declaredCommuteMin", item.declaredCommuteMin());
        node.put("bufferMin", schedule.bufferMin());
        node.put("fixedBooking", item.fixedBooking());
        node.put("mustVisit", item.mustVisit());
        return node;
    }

    /** 当天所有有坐标项的经纬度包围盒；无坐标返回 null。 */
    private Map<String, Object> buildBbox(List<ItemSchedule> items) {
        Double minLng = null;
        Double minLat = null;
        Double maxLng = null;
        Double maxLat = null;
        for (ItemSchedule schedule : items) {
            Double lng = schedule.item().lng();
            Double lat = schedule.item().lat();
            if (lng == null || lat == null) {
                continue;
            }
            minLng = minLng == null ? lng : Math.min(minLng, lng);
            maxLng = maxLng == null ? lng : Math.max(maxLng, lng);
            minLat = minLat == null ? lat : Math.min(minLat, lat);
            maxLat = maxLat == null ? lat : Math.max(maxLat, lat);
        }
        if (minLng == null) {
            return null;
        }
        Map<String, Object> bbox = new LinkedHashMap<>();
        bbox.put("minLng", minLng);
        bbox.put("minLat", minLat);
        bbox.put("maxLng", maxLng);
        bbox.put("maxLat", maxLat);
        return bbox;
    }

    // ------------------------------------------------------------ 数据源版本

    /**
     * 数据源版本，写入 {@code validation_run.datasource_versions}。
     *
     * <p><b>不得含密钥</b>。这里只写数据来源标识与配置指纹；
     * B 的 2.6 数据包到位后，{@code knowledge} / {@code amap} 改为读取数据包声明的版本号
     * （如 {@code knowledge: "2026-12-10"}、{@code amap: "fixture-2.6"}）。
     */
    Map<String, Object> buildDatasourceVersions() {
        Map<String, Object> versions = new LinkedHashMap<>();
        // 2.6 数据包：通勤 fixture 与标签映射（缺失时退回直线估算 / 空集）
        versions.put("commute", COMMUTE_SOURCE);
        versions.put("tags", TAGS_SOURCE);
        // 阶段三 §4：大模型来源标识（模型名/版本，绝不含 Key）
        versions.put("llm", llmModelId);
        // POI 知识库 / 开放时间：来自 V5 种子（B 的 2.2 CSV）
        versions.put("knowledge", KNOWLEDGE_VERSION);
        versions.put("categoryRules", rulesetVersion());
        versions.put("ruleset", rulesetVersion());
        versions.put("configHash", configService.configHash());
        return versions;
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