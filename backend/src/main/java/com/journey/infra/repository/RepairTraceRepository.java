package com.journey.infra.repository;

import com.journey.infra.entity.RepairTraceEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

/**
 * 修正轨迹仓储。
 *
 * <p>报告读取按 {@code runId} 查、{@code iteration} 升序；{@code id} 兜底保证
 * 同一轮次内多条时顺序稳定（例如一轮多个动作）。
 */
public interface RepairTraceRepository extends JpaRepository<RepairTraceEntity, Long> {

    List<RepairTraceEntity> findByRunIdOrderByIterationAscIdAsc(Long runId);

    long countByRunId(Long runId);
}