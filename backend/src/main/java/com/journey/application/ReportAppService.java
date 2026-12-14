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
    private final ObjectMapper objectMapper;

    public ReportAppService(ValidationRunRepository runRepository,
                            ValidationFindingRepository findingRepository,
                            ObjectMapper objectMapper) {
        this.runRepository = runRepository;
        this.findingRepository = findingRepository;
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
                findings.stream().map(this::toDto).toList(),
                List.of(),
                readMap(run.getInputSnapshot()),
                readMap(run.getReportSnapshot()),
                readMap(run.getDatasourceVersions()));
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