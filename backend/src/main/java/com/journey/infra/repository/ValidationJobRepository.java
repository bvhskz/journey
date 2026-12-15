package com.journey.infra.repository;

import com.journey.domain.enums.JobStatus;
import com.journey.domain.enums.JobType;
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

    /**
     * 幂等复用（按类型限定）。
     *
     * <p>4.3 修正任务的哈希是 {@code sha256("REPAIR:{runId}")}，必须限定
     * {@code type=REPAIR}，否则会与校验任务的哈希空间混在一起。
     */
    Optional<ValidationJobEntity> findFirstByTripIdAndTypeAndInputHashAndCreatedAtAfterOrderByIdDesc(
            Long tripId, JobType type, String inputHash, LocalDateTime since);

    /**
     * 「同一 run 只受理一次修正」的判定：该行程是否已存在同哈希的 REPAIR 任务。
     *
     * <p>不加表列即可实现——哈希里已经编码了 runId。
     */
    boolean existsByTripIdAndTypeAndInputHash(Long tripId, JobType type, String inputHash);
}