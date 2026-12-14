package com.journey.api;

import com.journey.api.dto.TripDayDto;
import com.journey.api.dto.TripDto;
import com.journey.application.TripAppService;
import com.journey.api.error.BizException;
import com.journey.api.error.ErrorCode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;

import static org.hamcrest.Matchers.emptyString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 契约 v3.2 {@code PUT /api/trips/{id}/preferences} 切片测试。
 */
@WebMvcTest(TripPreferencesController.class)
class TripPreferencesControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private TripAppService tripAppService;

    private static TripDto sampleDto() {
        return new TripDto(
                1L, "广州", LocalDate.of(2026, 12, 19), 2, "EASY", 150, 250,
                List.of("园林", "博物馆"), null, "TRANSIT", "DRAFT",
                OffsetDateTime.of(2026, 12, 14, 9, 0, 0, 0, ZoneOffset.ofHours(8)),
                List.of(new TripDayDto(10L, LocalDate.of(2026, 12, 19), "09:00:00", 1, List.of())));
    }

    @Test
    void updateReturnsUpdatedTrip() throws Exception {
        given(tripAppService.updatePreferences(eq(1L), any())).willReturn(sampleDto());

        mockMvc.perform(put("/api/trips/1/preferences")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"pace\":\"EASY\",\"budgetMin\":150,\"budgetMax\":250,"
                                + "\"tags\":[\"园林\",\"博物馆\"]}"))
                .andExpect(status().isOk())
                .andExpect(header().exists("X-Trace-Id"))
                .andExpect(jsonPath("$.status").value(0))
                .andExpect(jsonPath("$.data.pace").value("EASY"))
                .andExpect(jsonPath("$.data.budgetMin").value(150))
                .andExpect(jsonPath("$.data.budgetMax").value(250))
                .andExpect(jsonPath("$.data.tags[0]").value("园林"))
                .andExpect(jsonPath("$.traceId", not(emptyString())));
    }

    @Test
    void unknownTripReturns40401() throws Exception {
        given(tripAppService.updatePreferences(eq(1L), any()))
                .willThrow(new BizException(ErrorCode.NOT_FOUND, "行程不存在"));

        mockMvc.perform(put("/api/trips/1/preferences")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"pace\":\"EASY\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(40401));
    }

    @Test
    void nonDraftOrRunningJobReturns40901() throws Exception {
        given(tripAppService.updatePreferences(eq(1L), any()))
                .willThrow(new BizException(ErrorCode.CONFLICT, "仅草稿状态可修改偏好"));

        mockMvc.perform(put("/api/trips/1/preferences")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"pace\":\"EASY\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(40901));
    }

    @Test
    void outOfRangeBudgetReturns40001() throws Exception {
        mockMvc.perform(put("/api/trips/1/preferences")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"budgetMin\":6000}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(40001));
    }
}
