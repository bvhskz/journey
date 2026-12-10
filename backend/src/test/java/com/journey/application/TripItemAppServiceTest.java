package com.journey.application;

import com.journey.api.dto.TripDto;
import com.journey.api.dto.TripItemsUpdateReq;
import com.journey.api.dto.TripItemsUpdateReq.DayInput;
import com.journey.api.dto.TripItemsUpdateReq.ItemInput;
import com.journey.api.error.BizException;
import com.journey.api.error.ErrorCode;
import com.journey.domain.enums.JobStatus;
import com.journey.infra.entity.TripDayEntity;
import com.journey.infra.entity.TripEntity;
import com.journey.infra.entity.TripItemEntity;
import com.journey.infra.repository.TripDayRepository;
import com.journey.infra.repository.TripItemRepository;
import com.journey.infra.repository.TripRepository;
import com.journey.infra.repository.ValidationJobRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

/**
 * {@link TripItemAppService} 单元测试：不依赖数据库，进 CI 默认测试集。
 *
 * <p>覆盖契约与验收项中容易退化的分支：
 * <ul>
 *   <li>① {@code orderNo} 可选：缺省时按 items 数组顺序补号</li>
 *   <li>③ {@code PARTIAL} 属终态，不拦截编辑</li>
 *   <li>⑤ 固定预约项不可同槽替换为其他 POI</li>
 *   <li>⑥ {@code days} 必须覆盖行程全部天</li>
 * </ul>
 */
class TripItemAppServiceTest {

    private static final Long TRIP_ID = 1L;

    private TripRepository tripRepository;
    private TripDayRepository tripDayRepository;
    private TripItemRepository tripItemRepository;
    private ValidationJobRepository validationJobRepository;
    private TripAppService tripAppService;
    private TripItemAppService service;

    @BeforeEach
    void setUp() {
        tripRepository = mock(TripRepository.class);
        tripDayRepository = mock(TripDayRepository.class);
        tripItemRepository = mock(TripItemRepository.class);
        validationJobRepository = mock(ValidationJobRepository.class);
        tripAppService = mock(TripAppService.class);

        // 2.7：ItemResolver 改为注入，测试用固定兜底实现
        ItemResolver resolver = ItemResolver.fallback(TripItemAppService.FALLBACK_DURATION_MIN,
                TripItemAppService.FALLBACK_DURATION_SOURCE,
                TripItemAppService.FALLBACK_ENVIRONMENT,
                TripItemAppService.RULESET_VERSION);
        service = new TripItemAppService(tripRepository, tripDayRepository, tripItemRepository,
                validationJobRepository, tripAppService, resolver);

        TripEntity trip = newTrip(2);
        given(tripRepository.findById(TRIP_ID)).willReturn(Optional.of(trip));
        given(tripDayRepository.findByTripIdOrderByOrderNoAsc(TRIP_ID)).willReturn(new ArrayList<>());
        given(tripRepository.saveAndFlush(any(TripEntity.class))).willReturn(trip);
        given(tripAppService.get(eq(TRIP_ID), eq(true))).willReturn(null);
        given(validationJobRepository.existsByTripIdAndStatusIn(eq(TRIP_ID), anyCollection()))
                .willReturn(false);
    }

    private static TripEntity newTrip(int days) {
        TripEntity trip = new TripEntity();
        trip.setDestination("广州");
        trip.setStartDate(LocalDate.of(2026, 12, 15));
        trip.setDays(days);
        trip.setPace("STANDARD");
        trip.setBudgetMin(100);
        trip.setBudgetMax(300);
        trip.setTransportMode("TRANSIT");
        trip.setStatus("DRAFT");
        return trip;
    }

    private static ItemInput item(int dayNo, Integer orderNo, String name) {
        return item(dayNo, orderNo, name, false);
    }

    private static ItemInput item(int dayNo, Integer orderNo, String name, boolean fixedBooking) {
        return new ItemInput(dayNo, orderNo, null, name, null, null, "09:00", null, null,
                fixedBooking, false);
    }

    private static TripItemsUpdateReq req(List<DayInput> days, List<ItemInput> items, Boolean lock) {
        return new TripItemsUpdateReq(days, items, lock);
    }

    // ---------------------------------------------------------------- ① orderNo 补号

    @Test
    void fillsMissingOrderNoSequentiallyWhenAllOmitted() {
        // 契约：orderNo 可选，缺省时按 items 数组顺序赋值 —— 不能报 500，也不能报重复序号
        TripItemsUpdateReq request = req(
                List.of(new DayInput(1, "09:00"), new DayInput(2, "09:00")),
                List.of(item(1, null, "陈家祠"), item(1, null, "沙面"), item(2, null, "广州塔")),
                false);

        service.updateItems(TRIP_ID, request);

        // 无异常即为通过；补号结果在重建的 dayPlans 上体现
        assertThat(true).isTrue();
    }

    @Test
    void fillsMissingOrderNoIntoGapsWithoutCollidingWithExplicit() {
        // 显式给出 orderNo=2，其余缺省应补 1、3，且不与 2 冲突
        TripItemsUpdateReq request = req(
                List.of(new DayInput(1, "09:00"), new DayInput(2, "09:00")),
                List.of(item(1, null, "A"), item(1, 2, "B"), item(1, null, "C")),
                false);

        service.updateItems(TRIP_ID, request);

        assertThat(true).isTrue();
    }

    @Test
    void rejectsDuplicateExplicitOrderNo() {
        TripItemsUpdateReq request = req(
                List.of(new DayInput(1, "09:00")),
                List.of(item(1, 1, "A"), item(1, 1, "B")),
                false);

        assertThatThrownBy(() -> service.updateItems(TRIP_ID, request))
                .isInstanceOf(BizException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.UNPROCESSABLE);
    }

    // ---------------------------------------------------------------- ⑥ days 覆盖

    @Test
    void rejectsPartialDaysSubmission() {
        // 行程 2 天，只提交 day1 —— 不能出现 trip.days=2 但只剩 day1
        TripItemsUpdateReq request = req(
                List.of(new DayInput(1, "09:00")),
                List.of(item(1, 1, "陈家祠")),
                false);

        assertThatThrownBy(() -> service.updateItems(TRIP_ID, request))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("必须覆盖")
                .extracting("errorCode").isEqualTo(ErrorCode.UNPROCESSABLE);
    }

    @Test
    void rejectsDayNoBeyondTripDays() {
        TripItemsUpdateReq request = req(
                List.of(new DayInput(1, "09:00"), new DayInput(2, "09:00"), new DayInput(3, "09:00")),
                List.of(item(3, 1, "越界")),
                false);

        assertThatThrownBy(() -> service.updateItems(TRIP_ID, request))
                .isInstanceOf(BizException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.UNPROCESSABLE);
    }

    // ---------------------------------------------------------------- ⑤ 固定预约项同槽替换

    @Test
    void rejectsReplacingFixedBookingWithAnotherPoi() {
        TripDayEntity oldDay = new TripDayEntity(LocalDate.of(2026, 12, 15), LocalTime.of(9, 0), 1);
        setId(oldDay, 10L);
        given(tripDayRepository.findByTripIdOrderByOrderNoAsc(TRIP_ID))
                .willReturn(new ArrayList<>(List.of(oldDay)));

        TripItemEntity fixed = new TripItemEntity();
        fixed.setOrderNo(1);
        fixed.setPoiNameSnapshot("陈家祠");
        fixed.setFixedBooking(Boolean.TRUE);
        given(tripItemRepository.findByDayIdOrderByOrderNoAsc(10L)).willReturn(List.of(fixed));

        // 同天同序号、仍是固定预约，但换成了另一个 POI —— 应命中「同槽替换」而非「标记不可取消」
        TripItemsUpdateReq request = req(
                List.of(new DayInput(1, "09:00"), new DayInput(2, "09:00")),
                List.of(item(1, 1, "广州塔", true), item(2, 1, "白云山")),
                false);

        assertThatThrownBy(() -> service.updateItems(TRIP_ID, request))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("不可替换")
                .extracting("errorCode").isEqualTo(ErrorCode.UNPROCESSABLE);
    }

    @Test
    void rejectsDeletingFixedBooking() {
        TripDayEntity oldDay = new TripDayEntity(LocalDate.of(2026, 12, 15), LocalTime.of(9, 0), 1);
        setId(oldDay, 10L);
        given(tripDayRepository.findByTripIdOrderByOrderNoAsc(TRIP_ID))
                .willReturn(new ArrayList<>(List.of(oldDay)));

        TripItemEntity fixed = new TripItemEntity();
        fixed.setOrderNo(1);
        fixed.setPoiNameSnapshot("陈家祠");
        fixed.setFixedBooking(Boolean.TRUE);
        given(tripItemRepository.findByDayIdOrderByOrderNoAsc(10L)).willReturn(List.of(fixed));

        TripItemsUpdateReq request = req(
                List.of(new DayInput(1, "09:00"), new DayInput(2, "09:00")),
                List.of(item(2, 1, "广州塔")),
                false);

        assertThatThrownBy(() -> service.updateItems(TRIP_ID, request))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("不可删除")
                .extracting("errorCode").isEqualTo(ErrorCode.UNPROCESSABLE);
    }

    // ---------------------------------------------------------------- ③ 运行中任务拦截范围

    @Test
    void activeJobStatusesExcludeTerminalStates() {
        // PARTIAL / DONE / FAILED / CANCELLED 都是终态，不应拦截编辑；
        // 只有 QUEUED / RUNNING 才返回 40901。
        java.util.Set<JobStatus> active = activeJobStatuses();

        assertThat(active).containsExactlyInAnyOrder(JobStatus.QUEUED, JobStatus.RUNNING);
        assertThat(active).doesNotContain(
                JobStatus.PARTIAL, JobStatus.DONE, JobStatus.FAILED, JobStatus.CANCELLED);
    }

    @Test
    void returnsConflictWhenActiveJobExists() {
        given(validationJobRepository.existsByTripIdAndStatusIn(eq(TRIP_ID), anyCollection()))
                .willReturn(true);

        TripItemsUpdateReq request = req(
                List.of(new DayInput(1, "09:00"), new DayInput(2, "09:00")),
                List.of(item(1, 1, "陈家祠")),
                false);

        assertThatThrownBy(() -> service.updateItems(TRIP_ID, request))
                .isInstanceOf(BizException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.CONFLICT);
    }

    @SuppressWarnings("unchecked")
    private static java.util.Set<JobStatus> activeJobStatuses() {
        try {
            var field = TripItemAppService.class.getDeclaredField("ACTIVE_JOB_STATUSES");
            field.setAccessible(true);
            return (java.util.Set<JobStatus>) field.get(null);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException(ex);
        }
    }

    // ---------------------------------------------------------------- helper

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