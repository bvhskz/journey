package com.journey.application;

import com.journey.domain.enums.JobType;
import com.journey.infra.entity.ValidationJobEntity;
import com.journey.infra.repository.ValidationJobRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Optional;

/**
 * 修正任务的「建任务 / 读回」原子操作（4.3 P0-3）。
 *
 * <p><b>为什么单独成 Bean</b>：判定链是「先查幂等 → 再建任务」，并发下多个线程
 * 可能同时通过检查、各自建 job。V9 的唯一索引负责最终裁决，但<b>冲突后的处理
 * 必须在一个干净的事务里完成</b>：
 *
 * <p>在同一个 {@code @Transactional} 方法内 {@code saveAndFlush} 撞唯一冲突后，
 * Hibernate session 已标记为不可用，继续查询会报
 * {@code AssertionFailure: Entry for instance ... has a null identifier}；
 * 即使外层再提交，脏 session 也会在 flush 时再次抛错。
 *
 * <p>所以：
 * <ul>
 *   <li>{@link #createOrReadExisting} 用 {@code REQUIRES_NEW} 开<b>独立事务</b>建任务；</li>
 *   <li>冲突时该事务回滚、session 销毁，<b>调用方拿到异常</b>；</li>
 *   <li>{@link #findExistingId} 再开一个新的只读事务把已存在的 job 读回来。</li>
 * </ul>
 * 两个方法之间没有共享 session，所以互不干扰。
 */
@Component
public class RepairJobCreator {

    private static final Logger log = LoggerFactory.getLogger(RepairJobCreator.class);

    private final ValidationJobRepository jobRepository;

    public RepairJobCreator(ValidationJobRepository jobRepository) {
        this.jobRepository = jobRepository;
    }

    /**
     * 在<b>独立事务</b>里建修正任务。
     *
     * @throws DataIntegrityViolationException 唯一约束冲突（并发下已有同 run 的任务）
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Long create(Long tripId, String inputHash) {
        ValidationJobEntity saved = jobRepository.saveAndFlush(new ValidationJobEntity(
                tripId, JobType.REPAIR, inputHash,
                LocalDateTime.now(RepairJobService.BUSINESS_ZONE)));
        log.info("Repair job created id={} tripId={}", saved.getId(), tripId);
        return saved.getId();
    }

    /** 在<b>新事务</b>里读回已存在的同 run 修正任务（冲突后的兜底）。 */
    @Transactional(propagation = Propagation.REQUIRES_NEW, readOnly = true)
    public Optional<Long> findExistingId(Long tripId, String inputHash, LocalDateTime since) {
        return jobRepository
                .findFirstByTripIdAndTypeAndInputHashAndCreatedAtAfterOrderByIdDesc(
                        tripId, JobType.REPAIR, inputHash, since)
                .map(ValidationJobEntity::getId);
    }
}