package com.journey.application;

import com.journey.api.dto.OriginDto;
import com.journey.api.dto.TripCreateReq;
import com.journey.api.dto.TripDto;
import com.journey.api.error.BizException;
import com.journey.api.error.ErrorCode;
import com.journey.infra.entity.TripDayEntity;
import com.journey.infra.entity.TripEntity;
import com.journey.infra.repository.TripDayRepository;
import com.journey.infra.repository.TripItemRepository;
import com.journey.infra.repository.TripRepository;
import com.journey.infra.repository.ValidationJobRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

/**
 * 行程创建业务约束测试（TC-M1-04 回归）：
 * 目的地仅支持单城市，多城市输入应返回 42201。
 */
class TripAppServiceTest {

    private TripRepository tripRepository;
    private TripAppService service;

    @BeforeEach
    void setUp() {
        tripRepository = mock(TripRepository.class);
        TripDayRepository tripDayRepository = mock(TripDayRepository.class);
        TripItemRepository tripItemRepository = mock(TripItemRepository.class);
        ValidationJobRepository validationJobRepository = mock(ValidationJobRepository.class);
        service = new TripAppService(tripRepository, tripDayRepository, tripItemRepository,
                new ObjectMapper(),
                Clock.fixed(Instant.parse("2026-12-14T01:00:00Z"), ZoneId.of("Asia/Shanghai")),
                validationJobRepository);
        given(tripRepository.save(any(TripEntity.class)))
                .willAnswer(invocation -> {
                    TripEntity saved = invocation.getArgument(0);
                    ReflectionTestUtils.setField(saved, "id", 1L);
                    long dayId = 10L;
                    for (TripDayEntity day : saved.getDayPlans()) {
                        ReflectionTestUtils.setField(day, "id", dayId++);
                    }
                    return saved;
                });
    }

    private static TripCreateReq req(String destinationCity) {
        return new TripCreateReq(
                destinationCity,
                LocalDate.of(2026, 12, 20),
                2,
                "STANDARD",
                100,
                300,
                List.of("园林"),
                new OriginDto("广州南站", 113.2644, 23.1291),
                "TRANSIT");
    }

    @Test
    void createRejectsMultiCityDestinationWith42201() {
        assertThatThrownBy(() -> service.create(req("广州、深圳")))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("单城市")
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.UNPROCESSABLE);
    }

    @Test
    void createRejectsSeparatorOrSpaceSeparatedMultiCityDestination() {
        for (String bad : List.of("广州,深圳", "广州 深圳", "广州/深圳", "广州；深圳")) {
            assertThatThrownBy(() -> service.create(req(bad)))
                    .as("多城市输入应被拒绝: %s", bad)
                    .isInstanceOf(BizException.class)
                    .extracting(e -> ((BizException) e).getErrorCode())
                    .isEqualTo(ErrorCode.UNPROCESSABLE);
        }
    }

    @Test
    void createAcceptsSingleCityDestination() {
        TripDto dto = service.create(req("广州"));

        assertThat(dto.destinationCity()).isEqualTo("广州");
        assertThat(dto.dayPlans()).hasSize(2);
    }
}
