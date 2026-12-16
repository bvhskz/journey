package com.journey.application;

import com.journey.api.dto.CandidateItemDto;
import com.journey.api.dto.GenerateReq;
import com.journey.api.dto.GenerateRespDto;
import com.journey.api.dto.PreferencesDto;
import com.journey.api.dto.PreferencesOverrideDto;
import com.journey.api.dto.TripDto;
import com.journey.api.error.BizException;
import com.journey.api.error.ErrorCode;
import com.journey.domain.llm.LlmService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 生成候选行程（{@code POST /api/trips/{id}/generate}）。
 *
 * <p><b>越权防护（T12，任务书 §1）</b>：模型只允许输出
 * {@code dayNo / orderNo / name / cityHint}；
 * 即使返回 {@code durationMin} / {@code environment} / {@code startTime}，也<b>全部丢弃</b>——
 * 这些字段由类别规则与调度补齐，不允许模型指定。
 *
 * <p><b>降级优先于报错</b>：LLM 30s 超时 / 不可用 / 输出不合法 → 返回模板候选 +
 * {@code degraded=true}，HTTP 仍为 200。<b>只有不可降级的异常</b>（如行程不存在）才抛错。
 */
@Service
public class TripGenerateService {
    /** 阶段五 5.3：天数上限从配置读。 */
    private final ConfigService configService;


    private static final Logger log = LoggerFactory.getLogger(TripGenerateService.class);

    /** 天数上限的默认值；实际值由配置 rules.max-days 提供。 */
    static final int MAX_DAYS = 7;
    static final int MAX_ITEMS_PER_DAY = 10;
    static final int MAX_ITEMS_TOTAL = 70;
    static final int MAX_NAME_LENGTH = 128;

    /**
     * 模板候选池：无 LLM 时的确定性兜底，同输入同输出。
     *
     * <p><b>池内只放 POI 名称</b>——城市名由 {@code cityHint} 承担，
     * 空串绝不出现在池里（否则降级候选会产出名为「广州」或空名的「景点」）。
     */
    static final String[] TEMPLATE_POOL_GUANGZHOU = {
            "陈家祠", "永庆坊", "沙面", "广州塔", "白云山",
            "越秀公园", "广东省博物馆", "中山纪念堂", "北京路步行街", "南越王博物院"
    };

    /** 非广州城市的通用兜底池（同样只有 POI 名称）。 */
    static final String[] TEMPLATE_POOL_GENERIC = {
            "市中心步行街", "当地博物馆", "地标建筑", "城市公园",
            "历史老街", "美术馆", "特色小吃街", "观景台", "植物园", "文化广场"
    };

    private static final String PROMPT_TEMPLATE = """
            你是旅行规划助手。根据以下条件生成行程候选。

            城市：%s
            天数：%d
            节奏：%s
            偏好标签：%s
            预算：人均每日 %d–%d 元

            只输出 JSON，格式：
            {"candidates":[{"dayNo":1,"orderNo":1,"name":"景点名","cityHint":"城市名"}]}

            规则：
            - dayNo 从 1 到 %d，每天至少 1 项，最多 %d 项
            - orderNo 从 1 开始，每天内连续递增
            - name 必须是真实景点名称，不超过 30 字
            - 只输出 dayNo / orderNo / name / cityHint 四个字段，
              不要输出时长、开放时间、室内室外等任何其他字段
            - 按 dayNo、orderNo 升序排列
            """;

    private final LlmService llmService;
    private final TripAppService tripAppService;
    private final ObjectMapper objectMapper;

    @org.springframework.beans.factory.annotation.Autowired
    public TripGenerateService(LlmService llmService,
                               TripAppService tripAppService,
                               ObjectMapper objectMapper,
                                ConfigService configService) {
        this.llmService = llmService;
        this.tripAppService = tripAppService;
        this.objectMapper = objectMapper;
        this.configService = configService;
    }

    /** 测试兼容构造（阶段五 5.3）：不传 ConfigService 时用默认天数上限。 */
    public TripGenerateService(LlmService llmService,
                               TripAppService tripAppService,
                               ObjectMapper objectMapper) {
        this(llmService, tripAppService, objectMapper, null);
    }

    /**
     * 生成候选。
     *
     * @param tripId 行程 id
     * @param req    可选的偏好覆盖
     * @return 合并后的完整偏好 + 候选 + degraded 标记
     */
    public GenerateRespDto generate(Long tripId, GenerateReq req) {
        TripDto trip = tripAppService.get(tripId, false);
        if (trip == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "行程不存在");
        }

        PreferencesDto merged = mergePreferences(trip, req == null ? null : req.preferences());
        int days = trip.days() == null || trip.days() < 1 ? 1 : Math.min(trip.days(), maxDays());

        if (!llmService.available()) {
            log.info("Generate degraded: LLM not configured, using template");
            return new GenerateRespDto(merged, templateCandidates(trip, days), true);
        }

        LlmService.LlmResult result = llmService.completeJson(
                String.format(PROMPT_TEMPLATE,
                        blankTo(trip.destinationCity(), "未指定"),
                        days,
                        merged.pace(),
                        merged.tags().isEmpty() ? "无" : String.join("、", merged.tags()),
                        merged.budgetMin(), merged.budgetMax(),
                        days, MAX_ITEMS_PER_DAY),
                0.2);

        if (result.degraded()) {
            log.warn("Generate degraded: {}", result.reason());
            return new GenerateRespDto(merged, templateCandidates(trip, days), true);
        }

        List<CandidateItemDto> candidates = parseAndFilter(result.json(), days,
                trip.destinationCity());
        if (candidates.isEmpty()) {
            log.warn("Generate degraded: LLM_BAD_OUTPUT (no valid candidates)");
            return new GenerateRespDto(merged, templateCandidates(trip, days), true);
        }
        return new GenerateRespDto(merged, candidates, false);
    }

    // ------------------------------------------------------------ 偏好合并

    /**
     * 请求覆盖项 + 行程默认值合并。
     *
     * <p>覆盖项缺省字段沿用行程值；{@code budgetMin > budgetMax} 时改用行程值。
     */
    PreferencesDto mergePreferences(TripDto trip, PreferencesOverrideDto override) {
        String pace = trip.pace();
        Integer budgetMin = trip.budgetMin();
        Integer budgetMax = trip.budgetMax();
        List<String> tags = trip.tags() == null ? List.of() : trip.tags();

        if (override != null) {
            if (override.pace() != null && !override.pace().isBlank()) {
                String candidate = override.pace().trim().toUpperCase(Locale.ROOT);
                if (PreferenceParseService.PACES.contains(candidate)) {
                    pace = candidate;
                }
            }
            Integer min = override.budgetMin();
            Integer max = override.budgetMax();
            if (min != null && min >= 0 && min <= 5000) {
                budgetMin = min;
            }
            if (max != null && max >= 0 && max <= 5000) {
                budgetMax = max;
            }
            // 非 null 即生效：空数组表示「清空标签」，null 才表示沿用行程默认
            if (override.tags() != null) {
                tags = PreferenceParseService.sanitizeTags(
                        objectMapper.valueToTree(override.tags()));
            }
        }
        if (budgetMin != null && budgetMax != null && budgetMin > budgetMax) {
            // 冲突时退回行程值
            budgetMin = trip.budgetMin();
            budgetMax = trip.budgetMax();
        }
        return new PreferencesDto(
                pace == null ? "STANDARD" : pace,
                budgetMin == null ? 0 : budgetMin,
                budgetMax == null ? 0 : budgetMax,
                tags);
    }

    // ------------------------------------------------------------ 输出解析与过滤

    /**
     * 解析 LLM 输出并按白名单过滤。
     *
     * <p>只读取 4 个字段；其余字段（durationMin / environment / startTime 等）<b>直接忽略</b>，
     * 即使模型返回也不会进入响应或落库。
     */
    List<CandidateItemDto> parseAndFilter(String json, int days, String tripCity) {
        JsonNode root;
        try {
            root = objectMapper.readTree(json);
        } catch (JacksonException ex) {
            log.warn("Generate candidate parse failed: not JSON");
            return List.of();
        }
        if (root == null || !root.isObject()) {
            return List.of();
        }
        JsonNode array = root.get("candidates");
        if (array == null || !array.isArray()) {
            return List.of();
        }

        List<CandidateItemDto> accepted = new ArrayList<>();
        Set<String> seenDayOrder = new HashSet<>();
        Set<String> seenPerDay = new HashSet<>();

        for (JsonNode node : array) {
            if (node == null || !node.isObject()) {
                continue;
            }
            // —— 只取白名单字段，其余全部忽略（T12）——
            Integer dayNo = intOrNull(node, "dayNo");
            Integer orderNo = intOrNull(node, "orderNo");
            String name = textOrNull(node, "name");
            String cityHint = textOrNull(node, "cityHint");

            if (dayNo == null || dayNo < 1 || dayNo > days) {
                continue;
            }
            if (name == null || name.isBlank() || name.trim().length() > MAX_NAME_LENGTH) {
                continue;
            }
            String trimmedName = name.trim();
            // 兜底过滤：模型/模板误把城市名或空串当景点
            String city = tripCity;
            if (!trimmedName.isEmpty() && city != null && trimmedName.equals(city.trim())) {
                continue;
            }

            // orderNo 缺失或越界时由服务端按序补
            if (orderNo == null || orderNo < 1 || orderNo > MAX_ITEMS_PER_DAY) {
                orderNo = nextOrderNo(accepted, dayNo);
            }
            String key = dayNo + "#" + orderNo;
            if (!seenDayOrder.add(key)) {
                orderNo = nextOrderNo(accepted, dayNo);
                key = dayNo + "#" + orderNo;
                if (!seenDayOrder.add(key)) {
                    continue;
                }
            }
            // 同一天同名景点去重
            if (!seenPerDay.add(dayNo + ":" + trimmedName)) {
                continue;
            }
            if (accepted.size() >= MAX_ITEMS_TOTAL) {
                break;
            }
            accepted.add(new CandidateItemDto(dayNo, orderNo, trimmedName, cityHint));
        }

        accepted.sort(Comparator.comparing(CandidateItemDto::dayNo)
                .thenComparing(CandidateItemDto::orderNo));
        // 每天最多 10 项
        return trimPerDay(accepted);
    }

    private static int nextOrderNo(List<CandidateItemDto> accepted, int dayNo) {
        int max = 0;
        for (CandidateItemDto dto : accepted) {
            if (dto.dayNo() == dayNo) {
                max = Math.max(max, dto.orderNo());
            }
        }
        return Math.min(max + 1, MAX_ITEMS_PER_DAY);
    }

    private static List<CandidateItemDto> trimPerDay(List<CandidateItemDto> sorted) {
        List<CandidateItemDto> result = new ArrayList<>();
        int currentDay = -1;
        int count = 0;
        for (CandidateItemDto dto : sorted) {
            if (dto.dayNo() != currentDay) {
                currentDay = dto.dayNo();
                count = 0;
            }
            count++;
            if (count > MAX_ITEMS_PER_DAY) {
                continue;
            }
            result.add(dto);
        }
        return List.copyOf(result);
    }

    // ------------------------------------------------------------ 模板候选（确定性）

    /**
     * 无 LLM 时的模板候选：<b>同输入同输出</b>。
     *
     * <p>按城市匹配内置景点池，按天轮转分配；每天最多 10 项，总计最多 70 项。
     */
    List<CandidateItemDto> templateCandidates(TripDto trip, int days) {
        String city = trip.destinationCity();
        String[] pool = pickPool(city);
        List<CandidateItemDto> result = new ArrayList<>();
        int index = 0;
        for (int day = 1; day <= days; day++) {
            int perDay = Math.min(pool.length, MAX_ITEMS_PER_DAY);
            for (int order = 1; order <= perDay; order++) {
                String name = pool[index % pool.length];
                index++;
                result.add(new CandidateItemDto(day, order, name, city));
                if (result.size() >= MAX_ITEMS_TOTAL) {
                    return List.copyOf(result);
                }
            }
        }
        return List.copyOf(result);
    }

    private static String[] pickPool(String city) {
        return city != null && city.contains("广州") ? TEMPLATE_POOL_GUANGZHOU : TEMPLATE_POOL_GENERIC;
    }

    // ------------------------------------------------------------ 工具

    private static String blankTo(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    private static String textOrNull(JsonNode node, String field) {
        JsonNode v = node.get(field);
        return v == null || v.isNull() ? null : v.asString(null);
    }

    private static Integer intOrNull(JsonNode node, String field) {
        JsonNode v = node.get(field);
        if (v == null || v.isNull()) {
            return null;
        }
        if (v.isNumber()) {
            return v.asInt();
        }
        try {
            return Integer.parseInt(v.asString("").trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }
    /** 当前生效的天数上限（热生效）。 */
    private int maxDays() {
        return configService == null ? MAX_DAYS
                : configService.effective().maxDays();
    }

}