package com.journey.infra.repository;

import com.journey.infra.entity.ValidationFindingEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ValidationFindingRepository extends JpaRepository<ValidationFindingEntity, Long> {

    /** 按天序号、当天序号排序，便于前端直接按 itemRef.dayNo 分组。 */
    List<ValidationFindingEntity> findByRunIdOrderByItemDayNoAscItemOrderNoAscIdAsc(Long runId);

    long countByRunId(Long runId);
}