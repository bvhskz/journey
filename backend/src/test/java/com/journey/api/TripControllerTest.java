package com.journey.api;

import com.journey.api.dto.OriginDto;
import com.journey.api.dto.TripCreateReq;
import com.journey.api.dto.TripDayDto;
import com.journey.api.dto.TripDto;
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

import static org.hamcrest.Matchers.emptyString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 行程接口切片测试：不依赖数据库，进 CI 默认测试集。
 *
 * <p>结构与 {@code ContractSmokeTest} 一致，重点校验契约字段名与错误码。
 */
@WebMvcTest(TripController.class)
class TripControllerTest {

    private static final String VALID_BODY = """
            {
              "destinationCity": "广州",
              "startDate": "2026-12-12",
              "days": 2,
              "pace": "STANDARD",
              "budgetMin": 100,
              "budgetMax": 300,
              "tags": ["博物馆", "历史街区"],
              "origin": {"name": "广州南站"},
              "transportMode": "TRANSIT"
            }
            """;

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private TripAppService tripAppService;

    @MockitoBean
    private TripItemAppService tripItemAppService;

    private static TripDto sampleDto() {
        return new TripDto(
                1L, "广州", LocalDate.of(2026, 12, 12), 2, "STANDARD", 100, 300,
                List.of("博物馆", "历史街区"),
                new OriginDto("广州南站", null, null),
                "TRANSIT", "DRAFT",
                OffsetDateTime.of(2026, 12, 7, 20, 0, 0, 0, ZoneOffset.ofHours(8)),
                List.of(
                        new TripDayDto(10L, LocalDate.of(2026, 12, 12), "09:00:00", 1, List.of()),
                        new TripDayDto(11L, LocalDate.of(2026, 12, 13), "09:00:00", 2, List.of())
                ));
    }

    @Test
    void createReturns201WithTripDto() throws Exception {
        given(tripAppService.create(any(TripCreateReq.class))).willReturn(sampleDto());

        mockMvc.perform(post("/api/trips")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_BODY))
                .andExpect(status().isCreated())
                .andExpect(header().exists("X-Trace-Id"))
                .andExpect(jsonPath("$.status").value(0))
                .andExpect(jsonPath("$.message").value(""))
                .andExpect(jsonPath("$.success").value(true))
                // 契约字段名逐项断言，防止改名导致前端类型失配
                .andExpect(jsonPath("$.data.id").value(1))
                .andExpect(jsonPath("$.data.destinationCity").value("广州"))
                .andExpect(jsonPath("$.data.startDate").value("2026-12-12"))
                .andExpect(jsonPath("$.data.days").value(2))
                .andExpect(jsonPath("$.data.pace").value("STANDARD"))
                .andExpect(jsonPath("$.data.budgetMin").value(100))
                .andExpect(jsonPath("$.data.budgetMax").value(300))
                .andExpect(jsonPath("$.data.tags[0]").value("博物馆"))
                .andExpect(jsonPath("$.data.origin.name").value("广州南站"))
                .andExpect(jsonPath("$.data.transportMode").value("TRANSIT"))
                .andExpect(jsonPath("$.data.status").value("DRAFT"))
                // createdAt 必须是带偏移的 ISO 8601
                .andExpect(jsonPath("$.data.createdAt").value("2026-12-07T20:00:00+08:00"))
                .andExpect(jsonPath("$.data.dayPlans.length()").value(2))
                .andExpect(jsonPath("$.data.dayPlans[0].orderNo").value(1))
                .andExpect(jsonPath("$.data.dayPlans[0].dayStartTime").value("09:00:00"))
                .andExpect(jsonPath("$.traceId", not(emptyString())));
    }

    @Test
    void createRejectsBlankDestinationWith40001() throws Exception {
        String body = """
                {"destinationCity":"","startDate":"2026-12-12","days":2,"pace":"STANDARD",
                 "budgetMin":100,"budgetMax":300}
                """;

        mockMvc.perform(post("/api/trips")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(40001))
                .andExpect(jsonPath("$.success").value(false));
    }

    @Test
    void createRejectsDaysOutOfRangeWith40001() throws Exception {
        String body = """
                {"destinationCity":"广州","startDate":"2026-12-12","days":9,"pace":"STANDARD",
                 "budgetMin":100,"budgetMax":300}
                """;

        mockMvc.perform(post("/api/trips")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(40001));
    }

    @Test
    void createRejectsTooManyTagsWith40001() throws Exception {
        String body = """
                {"destinationCity":"广州","startDate":"2026-12-12","days":2,"pace":"STANDARD",
                 "budgetMin":100,"budgetMax":300,
                 "tags":["a","b","c","d","e","f"]}
                """;

        mockMvc.perform(post("/api/trips")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(40001));
    }

    /** 评审第 3 条：pace 必须是契约枚举，非法值 40001。 */
    @Test
    void createRejectsIllegalPaceWith40001() throws Exception {
        String body = """
                {"destinationCity":"广州","startDate":"2026-12-12","days":2,"pace":"FOO",
                 "budgetMin":100,"budgetMax":300}
                """;

        mockMvc.perform(post("/api/trips")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(40001));
    }

    /** 评审第 3 条：transportMode 必须是契约枚举，非法值 40001。 */
    @Test
    void createRejectsIllegalTransportModeWith40001() throws Exception {
        String body = """
                {"destinationCity":"广州","startDate":"2026-12-12","days":2,"pace":"STANDARD",
                 "budgetMin":100,"budgetMax":300,"transportMode":"ROCKET"}
                """;

        mockMvc.perform(post("/api/trips")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(40001));
    }

    /** transportMode 允许缺省，由 Service 兜底为 TRANSIT。 */
    @Test
    void createAllowsMissingTransportMode() throws Exception {
        given(tripAppService.create(any(TripCreateReq.class))).willReturn(sampleDto());

        String body = """
                {"destinationCity":"广州","startDate":"2026-12-12","days":2,"pace":"STANDARD",
                 "budgetMin":100,"budgetMax":300}
                """;

        mockMvc.perform(post("/api/trips")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated());
    }

    @Test
    void getReturnsTripDtoWithDefaultIncludeItems() throws Exception {
        given(tripAppService.get(eq(1L), anyBoolean())).willReturn(sampleDto());

        mockMvc.perform(get("/api/trips/1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value(0))
                .andExpect(jsonPath("$.data.id").value(1))
                .andExpect(jsonPath("$.data.dayPlans.length()").value(2));
    }
}