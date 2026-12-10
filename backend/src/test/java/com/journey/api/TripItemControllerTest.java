package com.journey.api;

import com.journey.api.dto.TripDayDto;
import com.journey.api.dto.TripDto;
import com.journey.api.dto.TripItemDto;
import com.journey.api.dto.TripItemsUpdateReq;
import com.journey.api.error.BizException;
import com.journey.api.error.ErrorCode;
import com.journey.application.TripAppService;
import com.journey.application.TripItemAppService;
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

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * {@code PUT /api/trips/{id}/items} 切片测试。
 *
 * <p>覆盖契约 v2 的第 3 个端点：成功保存（含 lock 置 READY）、行程不存在 40401、
 * 有运行中任务 40901、业务约束 42201、参数校验 40001。
 */
@WebMvcTest(TripController.class)
class TripItemControllerTest {

    private static final long TRIP_ID = 1L;

    private static final String VALID_BODY = """
            {
              "days": [
                {"dayNo": 1, "dayStartTime": "09:00"},
                {"dayNo": 2, "dayStartTime": "09:00"}
              ],
              "items": [
                {"dayNo": 1, "orderNo": 1, "poiName": "陈家祠", "requestedStartTime": "09:00",
                 "fixedBooking": true},
                {"dayNo": 2, "orderNo": 1, "poiName": "广州塔", "requestedStartTime": "09:00"}
              ],
              "lock": true
            }
            """;

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private TripAppService tripAppService;

    @MockitoBean
    private TripItemAppService tripItemAppService;

    /** 按契约顺序构造：id, orderNo, amapPoiId, poiName, lng, lat, categoryRuleId, durationMin,
     *  durationSource, environment, requestedStartTime, earliestStartTime, computedStartTime,
     *  computedEndTime, commuteMin, bufferMin, declaredCommuteMin, transportMode,
     *  openPeriodSnapshot, poiSource, poiFetchedAt, fixedBooking, mustVisit, rulesetVersion */
    private static TripItemDto item(long id, int orderNo, String amapId, String name,
                                    boolean fixed) {
        return new TripItemDto(
                id, orderNo, amapId, name, 113.246, 23.129,
                null,
                90, "fallback_rule", "UNKNOWN",
                "09:00:00", null, null, null,
                null, 10, null, null,
                null, null, null,
                fixed, false, "1.0.0");
    }

    private static TripDto readyTrip() {
        return new TripDto(
                TRIP_ID, "广州", LocalDate.of(2026, 12, 15), 2, "STANDARD", 100, 300,
                List.of("博物馆"),
                null,
                "TRANSIT", "READY",
                OffsetDateTime.of(2026, 12, 10, 11, 0, 0, 0, ZoneOffset.ofHours(8)),
                List.of(
                        new TripDayDto(10L, LocalDate.of(2026, 12, 15), "09:00:00", 1,
                                List.of(item(1L, 1, "B001", "陈家祠", true))),
                        new TripDayDto(11L, LocalDate.of(2026, 12, 16), "09:00:00", 2,
                                List.of(item(2L, 1, null, "广州塔", false)))
                ));
    }

    @Test
    void updateItemsReturns200WithReadyTrip() throws Exception {
        given(tripItemAppService.updateItems(eq(TRIP_ID), any(TripItemsUpdateReq.class)))
                .willReturn(readyTrip());

        mockMvc.perform(put("/api/trips/{id}/items", TRIP_ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_BODY))
                .andExpect(status().isOk())
                .andExpect(header().exists("X-Trace-Id"))
                .andExpect(jsonPath("$.status").value(0))
                .andExpect(jsonPath("$.message").value(""))
                .andExpect(jsonPath("$.success").value(true))
                // lock=true 后行程进入 READY
                .andExpect(jsonPath("$.data.status").value("READY"))
                .andExpect(jsonPath("$.data.dayPlans.length()").value(2))
                .andExpect(jsonPath("$.data.dayPlans[0].items[0].poiName").value("陈家祠"))
                .andExpect(jsonPath("$.data.dayPlans[0].items[0].durationMin").value(90))
                .andExpect(jsonPath("$.data.dayPlans[0].items[0].durationSource").value("fallback_rule"))
                .andExpect(jsonPath("$.data.dayPlans[0].items[0].fixedBooking").value(true));
    }

    @Test
    void updateItemsReturns40401WhenTripMissing() throws Exception {
        given(tripItemAppService.updateItems(eq(999L), any(TripItemsUpdateReq.class)))
                .willThrow(new BizException(ErrorCode.NOT_FOUND, "行程不存在: 999"));

        mockMvc.perform(put("/api/trips/{id}/items", 999L)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_BODY))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(40401))
                .andExpect(jsonPath("$.success").value(false));
    }

    @Test
    void updateItemsReturns40901WhenJobRunning() throws Exception {
        given(tripItemAppService.updateItems(eq(TRIP_ID), any(TripItemsUpdateReq.class)))
                .willThrow(new BizException(ErrorCode.CONFLICT, "行程存在运行中的校验任务，暂不可编辑"));

        mockMvc.perform(put("/api/trips/{id}/items", TRIP_ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_BODY))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(40901))
                .andExpect(jsonPath("$.success").value(false));
    }

    @Test
    void updateItemsReturns42201WhenBusinessRuleViolated() throws Exception {
        given(tripItemAppService.updateItems(eq(TRIP_ID), any(TripItemsUpdateReq.class)))
                .willThrow(new BizException(ErrorCode.UNPROCESSABLE, "第 1 天超过 10 项"));

        mockMvc.perform(put("/api/trips/{id}/items", TRIP_ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_BODY))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.status").value(42201))
                .andExpect(jsonPath("$.success").value(false));
    }

    @Test
    void updateItemsReturns40001WhenDaysEmpty() throws Exception {
        String body = """
                {"days": [], "items": [], "lock": false}
                """;

        mockMvc.perform(put("/api/trips/{id}/items", TRIP_ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(40001))
                .andExpect(jsonPath("$.success").value(false));
    }

    @Test
    void updateItemsReturns40001WhenItemHasNoPoiName() throws Exception {
        String body = """
                {
                  "days": [{"dayNo": 1, "dayStartTime": "09:00"}],
                  "items": [{"dayNo": 1, "orderNo": 1, "poiName": ""}],
                  "lock": false
                }
                """;

        mockMvc.perform(put("/api/trips/{id}/items", TRIP_ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(40001));
    }

    @Test
    void updateItemsReturns40001WhenOrderNoExceedsTen() throws Exception {
        String body = """
                {
                  "days": [{"dayNo": 1, "dayStartTime": "09:00"}],
                  "items": [{"dayNo": 1, "orderNo": 11, "poiName": "某处"}],
                  "lock": false
                }
                """;

        mockMvc.perform(put("/api/trips/{id}/items", TRIP_ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(40001));
    }
}