package com.journey.application;

import com.journey.api.dto.FindingDto;
import com.journey.api.dto.ItemRefDto;
import com.journey.api.dto.ReportDto;
import com.journey.api.error.BizException;
import com.journey.api.error.ErrorCode;
import com.journey.domain.enums.FindingLevel;
import com.journey.domain.enums.RuleCode;
import com.journey.infra.entity.ValidationFindingEntity;
import com.journey.infra.entity.ValidationRunEntity;
import com.journey.api.dto.RepairTraceDto;
import com.journey.infra.entity.RepairTraceEntity;
import com.journey.infra.repository.RepairTraceRepository;
import com.journey.infra.repository.ValidationFindingRepository;
import com.journey.infra.repository.ValidationRunRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 报告查询服务，实现 {@code GET /api/trips/{id}/report}。
 *
 * <p><b>只读</b>：直接读 {@code validation_run} 与 {@code validation_finding} 的快照，不重算。
 * {@code runId} 缺省时返回该行程最近一次运行。
 *
 * <p>2.4 阶段 {@code score} 为 null（评分属 2.5/阶段四），修正未接入故 {@code status} 也为 null。
 * findings 已按 {@code itemRef.dayNo} 升序返回，前端可直接分组。
 */
@Service
public class ReportAppService {

    private static final Logger log = LoggerFactory.getLogger(ReportAppService.class);

    private final ValidationRunRepository runRepository;
    private final ValidationFindingRepository findingRepository;
    private final RepairTraceRepository repairTraceRepository;
    private final ObjectMapper objectMapper;

    public ReportAppService(ValidationRunRepository runRepository,
                            ValidationFindingRepository findingRepository,
                            RepairTraceRepository repairTraceRepository,
                            ObjectMapper objectMapper) {
        this.runRepository = runRepository;
        this.findingRepository = findingRepository;
        this.repairTraceRepository = repairTraceRepository;
        this.objectMapper = objectMapper;
    }

    /**
     * 读取报告。行程或运行不存在时抛 40401。
     */
    @Transactional(readOnly = true)
    public ReportDto getReport(Long tripId, Long runId) {
        ValidationRunEntity run = (runId == null)
                ? runRepository.findFirstByTripIdOrderByIdDesc(tripId).orElse(null)
                : runRepository.findByIdAndTripId(runId, tripId).orElse(null);

        if (run == null) {
            throw new BizException(ErrorCode.NOT_FOUND,
                    runId == null ? "该行程暂无校验报告" : "运行不存在: " + runId);
        }

        List<ValidationFindingEntity> findings =
                findingRepository.findByRunIdOrderByItemDayNoAscItemOrderNoAscIdAsc(run.getId());

        return new ReportDto(
                run.getId(),
                run.getTripId(),
                run.getRulesetVersion(),
                run.getConfigHash(),
                run.getScore(),
                run.getStatus(),
                run.getIterations() == null ? 0 : run.getIterations(),
                // 稳定排序：增量重校验后 findings 的物理顺序是「未受影响天 → 受影响天 → R4.1」，
// 与全量校验不同。契约要求展示顺序稳定，这里统一按 (dayNo, orderNo, ruleCode) 升序。
                findings.stream()
                        .sorted(java.util.Comparator
                                .comparing((com.journey.infra.entity.ValidationFindingEntity f) ->
                                        f.getItemDayNo() == null ? Integer.MAX_VALUE : f.getItemDayNo())
                                .thenComparing(f -> f.getItemOrderNo() == null
                                        ? Integer.MAX_VALUE : f.getItemOrderNo())
                                .thenComparing(f -> f.getRuleCode() == null
                                        ? "" : f.getRuleCode().getCode()))
                        .map(this::toDto).toList(),
                loadRepairTrace(run.getId()),
                readMap(run.getInputSnapshot()),
                readMap(run.getReportSnapshot()),
                readMap(run.getDatasourceVersions()));
    }

    /**
     * 读取并投影修正轨迹。
     *
     * <p><b>未修正的运行返回空列表</b>（契约要求 {@code repairTrace: []}），不返回 null。
     *
     * <p><b>targetItem 用落库的坐标列还原，不 join 当前 trip_item</b>：
     * 修正会新建 run，旧 item 可能已被替换或删除；落库时写的是<b>修正前坐标</b>，
     * 正是契约要的语义。
     *
     * <p><b>按 iteration 升序</b>（同轮次按 id 兜底），与引擎 trace 的顺序一致。
     */
    private List<RepairTraceDto> loadRepairTrace(Long runId) {
        List<RepairTraceEntity> rows =
                repairTraceRepository.findByRunIdOrderByIterationAscIdAsc(runId);
        if (rows.isEmpty()) {
            return List.of();
        }
        List<RepairTraceDto> result = new java.util.ArrayList<>(rows.size());
        for (RepairTraceEntity t : rows) {
            // 只有两列都为空才是「无具体目标」；只要 dayNo 非空就必须还原成对象
            ItemRefDto target = (t.getTargetDayNo() == null && t.getTargetOrderNo() == null)
                    ? null
                    : new ItemRefDto(
                            t.getTargetDayNo() == null ? 0 : t.getTargetDayNo(),
                            t.getTargetOrderNo() == null ? 0 : t.getTargetOrderNo());
            result.add(new RepairTraceDto(
                    t.getIteration(),
                    t.getActionCode(),
                    target,
                    t.getFailCountBefore(),
                    t.getFailCountAfter(),
                    t.getWeightedPenaltyBefore(),
                    t.getWeightedPenaltyAfter(),
                    t.getScoreBefore(),
                    t.getScoreAfter(),
                    t.getAccepted(),
                    t.getReason()));
        }
        return result;
    }

    /**
     * 实体 → FindingDto。
     *
     * <p><b>itemRef 还原规则（契约 v2.0.1）</b>：仅当两列<b>都为 null</b> 才是 trip 级
     * （itemRef = null）；只要 dayNo 非空就必须还原成对象，其中 orderNo = 0 表示日级规则。
     * 若把 orderNo=0 误判为 trip 级，前端步骤 3/4 会挂不上当天。
     */
    private FindingDto toDto(ValidationFindingEntity entity) {
        boolean tripLevel = entity.getItemDayNo() == null && entity.getItemOrderNo() == null;
        ItemRefDto ref = tripLevel
                ? null
                : new ItemRefDto(entity.getItemDayNo(), entity.getItemOrderNo());
        return new FindingDto(
                ref,
                entity.getRuleCode(),
                entity.getRuleVersion(),
                entity.getLevel() == null ? FindingLevel.UNKNOWN : entity.getLevel(),
                readMap(entity.getEvidence()),
                entity.getSuggestion(),
                entity.getPenalty(),
                entity.getCapped(),
                entity.getDurationSource());
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> readMap(String json) {
        if (json == null || json.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            Object parsed = objectMapper.readValue(json, Map.class);
            return parsed instanceof Map ? (Map<String, Object>) parsed : new LinkedHashMap<>();
        } catch (JacksonException ex) {
            log.warn("Unable to parse json: {}", json);
            return new LinkedHashMap<>();
        }
    }
}