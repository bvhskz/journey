package com.journey.infra.repository;

import com.journey.infra.entity.ValidationRunEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ValidationRunRepository extends JpaRepository<ValidationRunEntity, Long> {

    /** 该行程最近一次运行（report 缺省 runId 时使用）。 */
    Optional<ValidationRunEntity> findFirstByTripIdOrderByIdDesc(Long tripId);

    /** 指定运行且必须属于该行程。 */
    Optional<ValidationRunEntity> findByIdAndTripId(Long id, Long tripId);

    Optional<ValidationRunEntity> findByJobId(Long jobId);

    List<ValidationRunEntity> findByTripIdOrderByIdDesc(Long tripId);
}