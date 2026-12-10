package com.journey.application;

import com.journey.api.dto.JobAcceptedDto;
import com.journey.api.error.BizException;
import com.journey.api.error.ErrorCode;
import com.journey.domain.enums.JobStatus;
import com.journey.domain.enums.JobType;
import com.journey.infra.entity.TripDayEntity;
import com.journey.infra.entity.TripEntity;
import com.journey.infra.entity.ValidationJobEntity;
import com.journey.infra.repository.TripDayRepository;
import com.journey.infra.repository.TripItemRepository;
import com.journey.infra.repository.TripRepository;
import com.journey.infra.repository.ValidationJobRepository;
import com.journey.infra.repository.ValidationRunRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * {@link ValidationJobService} 单元测试。
 *
 * <p>核心覆盖验收项「同行程同输入哈希 10 秒内重复提交返回同一 jobId」：
 * 幂等判定必须早于「运行中任务」判定，否则任务还在 RUNNING 时重复提交会误报 409。
 */
class ValidationJobServiceTest {

    private static final Long TRIP_ID = 1L;
    private static final Long JOB_ID = 7L;

    private TripRepository tripRepository;
    private TripDayRepository tripDayRepository;
    private TripItemRepository tripItemRepository;
    private ValidationJobRepository jobRepository;
    private ValidationRunRepository runRepository;
    private ValidationJobRunner jobRunner;
    private ValidationJobService service;

    @BeforeEach
    void setUp() {
        tripRepository = mock(TripRepository.class);
        tripDayRepository = mock(TripDayRepository.class);
        tripItemRepository = mock(TripItemRepository.class);
        jobRepository = mock(ValidationJobRepository.class);
        runRepository = mock(ValidationRunRepository.class);
        jobRunner = mock(ValidationJobRunner.class);

        ValidationOrchestrator orchestrator = mock(ValidationOrchestrator.class);
        given(orchestrator.rulesetVersion()).willReturn("1.0.0");

        service = new ValidationJobService(tripRepository, tripDayRepository, tripItemRepository,
                jobRepository, runRepository, jobRunner, orchestrator, new ObjectMapper());

        TripEntity trip = new TripEntity();
        trip.setDestination("广州");
        trip.setStartDate(LocalDate.of(2026, 12, 15));
        trip.setDays(2);
        trip.setPace("STANDARD");
        trip.setTransportMode("TRANSIT");
        trip.setStatus("READY");
        given(tripRepository.findById(TRIP_ID)).willReturn(Optional.of(trip));

        TripDayEntity day = new TripDayEntity(LocalDate.of(2026, 12, 15), java.time.LocalTime.of(9, 0), 1);
        given(tripDayRepository.findByTripIdOrderByOrderNoAsc(TRIP_ID))
                .willReturn(new ArrayList<>(List.of(day)));
        // 有可校验项目
        given(tripItemRepository.countByDayIdIn(anyCollection())).willReturn(2L);
        given(tripItemRepository.findByDayIdOrderByOrderNoAsc(any())).willReturn(List.of());
    }

    private static ValidationJobEntity existingJob() {
        ValidationJobEntity job = new ValidationJobEntity(TRIP_ID, JobType.VALIDATE, "hash",
                LocalDateTime.now(ValidationJobService.BUSINESS_ZONE).minusSeconds(3));
        setId(job, JOB_ID);
        return job;
    }

    // ---------------------------------------------------------------- ② 幂等早于 409

    @Test
    void reusesExistingJobEvenWhenJobStillRunning() {
        // 同输入 + 已有 RUNNING 任务 → 必须返回同一 jobId，而不是 409
        given(jobRepository.findFirstByTripIdAndInputHashAndCreatedAtAfterOrderByIdDesc(
                eq(TRIP_ID), anyString(), any())).willReturn(Optional.of(existingJob()));
        given(jobRepository.existsByTripIdAndStatusIn(eq(TRIP_ID),
                eq(java.util.EnumSet.of(JobStatus.QUEUED, JobStatus.RUNNING)))).willReturn(true);

        JobAcceptedDto accepted = service.submit(TRIP_ID, Boolean.FALSE);

        assertThat(accepted.jobId()).isNotNull();
        // 未新建任务，也未启动异步
        verify(jobRepository, never()).save(any(ValidationJobEntity.class));
        verify(jobRunner, never()).runAsync(anyLong(), anyString());
    }

    @Test
    void returnsConflictWhenDifferentInputWhileJobRunning() {
        // 不同输入（幂等未命中）+ 运行中任务 → 40901
        given(jobRepository.findFirstByTripIdAndInputHashAndCreatedAtAfterOrderByIdDesc(
                eq(TRIP_ID), anyString(), any())).willReturn(Optional.empty());
        given(jobRepository.existsByTripIdAndStatusIn(eq(TRIP_ID),
                eq(java.util.EnumSet.of(JobStatus.QUEUED, JobStatus.RUNNING)))).willReturn(true);

        assertThatThrownBy(() -> service.submit(TRIP_ID, Boolean.FALSE))
                .isInstanceOf(BizException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.CONFLICT);

        verify(jobRepository, never()).save(any(ValidationJobEntity.class));
    }

    @Test
    void forceBypassesIdempotencyAndCreatesNewJob() {
        given(jobRepository.findFirstByTripIdAndInputHashAndCreatedAtAfterOrderByIdDesc(
                eq(TRIP_ID), anyString(), any())).willReturn(Optional.of(existingJob()));
        given(jobRepository.save(any(ValidationJobEntity.class))).willAnswer(inv -> {
            ValidationJobEntity entity = inv.getArgument(0);
            setId(entity, JOB_ID);
            return entity;
        });

        JobAcceptedDto accepted = service.submit(TRIP_ID, Boolean.TRUE);

        assertThat(accepted.jobId()).isEqualTo(JOB_ID);
        ArgumentCaptor<ValidationJobEntity> captor = ArgumentCaptor.forClass(ValidationJobEntity.class);
        verify(jobRepository).save(captor.capture());
        assertThat(captor.getValue().getStatus()).isEqualTo(JobStatus.QUEUED);
        assertThat(captor.getValue().getProgress()).isZero();
    }

    @Test
    void rejectsWhenTripHasNoItems() {
        given(tripItemRepository.countByDayIdIn(anyCollection())).willReturn(0L);

        assertThatThrownBy(() -> service.submit(TRIP_ID, Boolean.FALSE))
                .isInstanceOf(BizException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.UNPROCESSABLE);
    }

    @Test
    void rejectsWhenTripMissing() {
        given(tripRepository.findById(999L)).willReturn(Optional.empty());

        assertThatThrownBy(() -> service.submit(999L, Boolean.FALSE))
                .isInstanceOf(BizException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.NOT_FOUND);
    }

    private static void setId(Object entity, Long id) {
        try {
            var field = entity.getClass().getDeclaredField("id");
            field.setAccessible(true);
            field.set(entity, id);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException(ex);
        }
    }
}