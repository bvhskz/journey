package com.journey.application;

import com.journey.api.dto.PreferencesOverrideDto;
import com.journey.api.dto.TripDto;
import com.journey.api.error.BizException;
import com.journey.api.error.ErrorCode;
import com.journey.infra.entity.TripEntity;
import com.journey.infra.repository.TripDayRepository;
import com.journey.infra.repository.TripItemRepository;
import com.journey.infra.repository.TripRepository;
import com.journey.infra.repository.ValidationJobRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/**
 * 契约 v3.2 {@code PUT /api/trips/{id}/preferences} 应用服务测试。
 */
class TripPreferencesAppServiceTest {

    private static final long TRIP_ID = 1L;

    private TripRepository tripRepository;
    private TripDayRepository tripDayRepository;
    private TripItemRepository tripItemRepository;
    private ValidationJobRepository validationJobRepository;
    private TripAppService service;
    private TripEntity trip;

    @BeforeEach
    void setUp() {
        tripRepository = mock(TripRepository.class);
        tripDayRepository = mock(TripDayRepository.class);
        tripItemRepository = mock(TripItemRepository.class);
        validationJobRepository = mock(ValidationJobRepository.class);
        service = new TripAppService(tripRepository, tripDayRepository, tripItemRepository,
                new ObjectMapper(),
                Clock.fixed(Instant.parse("2026-12-14T01:00:00Z"), ZoneId.of("Asia/Shanghai")),
                validationJobRepository);

        trip = new TripEntity();
        trip.setDestination("广州");
        trip.setStartDate(LocalDate.of(2026, 12, 19));
        trip.setDays(2);
        trip.setPace("STANDARD");
        trip.setBudgetMin(100);
        trip.setBudgetMax(300);
        trip.setTags("[\"博物馆\"]");
        trip.setTransportMode("TRANSIT");
        trip.setStatus("DRAFT");
        trip.setCreatedAt(LocalDateTime.of(2026, 12, 14, 9, 0));

        given(tripRepository.findById(TRIP_ID)).willReturn(Optional.of(trip));
        given(tripRepository.save(any(TripEntity.class))).willReturn(trip);
        given(tripDayRepository.findByTripIdOrderByOrderNoAsc(TRIP_ID)).willReturn(List.of());
        given(validationJobRepository.existsByTripIdAndStatusIn(eq(TRIP_ID), anyCollection()))
                .willReturn(false);
    }

    @Test
    void updatesProvidedFieldsOnly() {
        TripDto dto = service.updatePreferences(TRIP_ID,
                new PreferencesOverrideDto("EASY", 150, 250, List.of("园林", "博物馆")));

        assertThat(dto.pace()).isEqualTo("EASY");
        assertThat(dto.budgetMin()).isEqualTo(150);
        assertThat(dto.budgetMax()).isEqualTo(250);
        assertThat(dto.tags()).containsExactly("园林", "博物馆");
        assertThat(trip.getPace()).isEqualTo("EASY");
        assertThat(trip.getBudgetMin()).isEqualTo(150);
        assertThat(trip.getBudgetMax()).isEqualTo(250);
        assertThat(trip.getTags()).isEqualTo("[\"园林\",\"博物馆\"]");
        verify(tripRepository).save(trip);
    }

    @Test
    void nullFieldsKeepExistingValues() {
        TripDto dto = service.updatePreferences(TRIP_ID,
                new PreferencesOverrideDto(null, null, null, null));

        assertThat(dto.pace()).isEqualTo("STANDARD");
        assertThat(dto.budgetMin()).isEqualTo(100);
        assertThat(dto.budgetMax()).isEqualTo(300);
        assertThat(dto.tags()).containsExactly("博物馆");
    }

    @Test
    void emptyTagsClearTags() {
        TripDto dto = service.updatePreferences(TRIP_ID,
                new PreferencesOverrideDto(null, null, null, List.of()));

        assertThat(dto.tags()).isEmpty();
        assertThat(trip.getTags()).isEqualTo("[]");
    }

    @Test
    void unknownTripReturns404() {
        given(tripRepository.findById(TRIP_ID)).willReturn(Optional.empty());

        assertThatThrownBy(() -> service.updatePreferences(TRIP_ID,
                new PreferencesOverrideDto("EASY", null, null, null)))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.NOT_FOUND);
    }

    @Test
    void runningJobReturns409() {
        given(validationJobRepository.existsByTripIdAndStatusIn(eq(TRIP_ID), anyCollection()))
                .willReturn(true);

        assertThatThrownBy(() -> service.updatePreferences(TRIP_ID,
                new PreferencesOverrideDto("EASY", null, null, null)))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.CONFLICT);
    }

    @Test
    void nonDraftReturns409() {
        trip.setStatus("READY");

        assertThatThrownBy(() -> service.updatePreferences(TRIP_ID,
                new PreferencesOverrideDto("EASY", null, null, null)))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.CONFLICT);
    }

    @Test
    void invalidBudgetReturns422() {
        assertThatThrownBy(() -> service.updatePreferences(TRIP_ID,
                new PreferencesOverrideDto(null, 300, 200, null)))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.UNPROCESSABLE);
    }

    @Test
    void invalidPaceReturns422() {
        assertThatThrownBy(() -> service.updatePreferences(TRIP_ID,
                new PreferencesOverrideDto("RELAXED", null, null, null)))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.UNPROCESSABLE);
    }

    @Test
    void tooManyTagsReturns422() {
        assertThatThrownBy(() -> service.updatePreferences(TRIP_ID,
                new PreferencesOverrideDto(null, null, null,
                        List.of("a", "b", "c", "d", "e", "f"))))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.UNPROCESSABLE);
    }
}
