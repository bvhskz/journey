package com.journey.infra.repository;

import com.journey.domain.enums.JobStatus;
import com.journey.infra.entity.ValidationJobEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface ValidationJobRepository extends JpaRepository<ValidationJobEntity, Long> {

    /** 该行程是否已有未完成的任务（用于 40901 判定）。 */
    boolean existsByTripIdAndStatusIn(Long tripId, Collection<JobStatus> statuses);

    /** 幂等复用：取该行程该哈希在 since 之后最近的已完成/进行中任务。 */
    Optional<ValidationJobEntity> findFirstByTripIdAndInputHashAndCreatedAtAfterOrderByIdDesc(
            Long tripId, String inputHash, LocalDateTime since);

    /** 该行程最近一次任务（用于 resultSummary 或调试）。 */
    List<ValidationJobEntity> findByTripIdOrderByIdDesc(Long tripId);
}