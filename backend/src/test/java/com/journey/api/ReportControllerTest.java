package com.journey.api;

import com.journey.api.dto.FindingDto;
import com.journey.api.dto.ItemRefDto;
import com.journey.api.dto.ReportDto;
import com.journey.api.error.BizException;
import com.journey.api.error.ErrorCode;
import com.journey.application.ReportAppService;
import com.journey.domain.enums.FindingLevel;
import com.journey.domain.enums.RuleCode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * {@code GET /api/trips/{id}/report} 切片测试。
 *
 * <p>重点验证契约 v2.0.1 的 itemRef 三态：
 * 项级（orderNo 1–10）、日级（orderNo=0）、trip 级（null）。
 */
@WebMvcTest(ReportController.class)
class ReportControllerTest {

    private static final Long TRIP_ID = 1L;
    private static final Long RUN_ID = 7L;

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private ReportAppService reportAppService;

    private static Map<String, Object> facts(String reason) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("reason", reason);
        return map;
    }

    /** 项级（orderNo=1）+ 日级（orderNo=0）+ trip 级（itemRef=null）三种样本。 */
    private static ReportDto sampleReport() {
        return new ReportDto(
                RUN_ID,
                TRIP_ID,
                "1.0.0",
                "0000000000000000000000000000000000000000000000000000000000000000",
                // 2.4 阶段评分未接入，score 为 null
                null,
                null,
                0,
                List.of(
                        new FindingDto(new ItemRefDto(1, 0), RuleCode.R2_4, "1.0.0",
                                FindingLevel.UNKNOWN, facts("RULE_NOT_IMPLEMENTED"),
                                "日级规则引擎尚未接入", 0, Boolean.FALSE, null),
                        new FindingDto(new ItemRefDto(1, 1), RuleCode.R2_3, "1.0.0",
                                FindingLevel.UNKNOWN, facts("RULE_NOT_IMPLEMENTED"),
                                "规则引擎尚未接入", 0, Boolean.FALSE, "fallback_rule"),
                        new FindingDto(null, RuleCode.R4_1, "1.0.0",
                                FindingLevel.PASS, facts("BUDGET_OK"),
                                null, 0, Boolean.FALSE, null)
                ),
                List.of(),
                Map.of("tripId", TRIP_ID, "rulesetVersion", "1.0.0"),
                Map.of(),
                Map.of());
    }

    @Test
    void reportReturns200WithThreeItemRefKinds() throws Exception {
        given(reportAppService.getReport(eq(TRIP_ID), isNull())).willReturn(sampleReport());

        mockMvc.perform(get("/api/trips/{id}/report", TRIP_ID))
                .andExpect(status().isOk())
                .andExpect(header().exists("X-Trace-Id"))
                .andExpect(jsonPath("$.status").value(0))
                .andExpect(jsonPath("$.message").value(""))
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.runId").value(RUN_ID))
                .andExpect(jsonPath("$.data.tripId").value(TRIP_ID))
                .andExpect(jsonPath("$.data.rulesetVersion").value("1.0.0"))
                // 评分未接入：score 为 null
                .andExpect(jsonPath("$.data.score").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.data.iterations").value(0))
                .andExpect(jsonPath("$.data.findings.length()").value(3))
                .andExpect(jsonPath("$.data.repairTrace.length()").value(0))
                // 日级：itemRef 必须是对象且 orderNo=0，不能是 null
                .andExpect(jsonPath("$.data.findings[0].itemRef.dayNo").value(1))
                .andExpect(jsonPath("$.data.findings[0].itemRef.orderNo").value(0))
                .andExpect(jsonPath("$.data.findings[0].ruleCode").value("R2.4"))
                // 项级
                .andExpect(jsonPath("$.data.findings[1].itemRef.orderNo").value(1))
                .andExpect(jsonPath("$.data.findings[1].ruleCode").value("R2.3"))
                .andExpect(jsonPath("$.data.findings[1].durationSource").value("fallback_rule"))
                // trip 级：itemRef 为 null
                .andExpect(jsonPath("$.data.findings[2].itemRef").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.data.findings[2].ruleCode").value("R4.1"));
    }

    @Test
    void reportPassesRunIdQueryParam() throws Exception {
        given(reportAppService.getReport(eq(TRIP_ID), eq(RUN_ID))).willReturn(sampleReport());

        mockMvc.perform(get("/api/trips/{id}/report", TRIP_ID).param("runId", RUN_ID.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.runId").value(RUN_ID));
    }

    @Test
    void reportReturns40401WhenNoRun() throws Exception {
        given(reportAppService.getReport(eq(TRIP_ID), isNull()))
                .willThrow(new BizException(ErrorCode.NOT_FOUND, "该行程暂无校验报告"));

        mockMvc.perform(get("/api/trips/{id}/report", TRIP_ID))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(40401))
                .andExpect(jsonPath("$.success").value(false));
    }

    @Test
    void reportReturns40401WhenRunIdNotBelongToTrip() throws Exception {
        given(reportAppService.getReport(eq(TRIP_ID), eq(999L)))
                .willThrow(new BizException(ErrorCode.NOT_FOUND, "运行不存在: 999"));

        mockMvc.perform(get("/api/trips/{id}/report", TRIP_ID).param("runId", "999"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(40401));
    }

    @Test
    void reportReturns40001WhenRunIdNotPositive() throws Exception {
        mockMvc.perform(get("/api/trips/{id}/report", TRIP_ID).param("runId", "0"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(40001));
    }
}