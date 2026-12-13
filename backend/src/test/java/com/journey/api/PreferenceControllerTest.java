package com.journey.api;

import com.journey.api.dto.PreferencesParseResultDto;
import com.journey.application.PreferenceParseService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.hamcrest.Matchers.emptyString;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 契约 v3.1 无 tripId 偏好解析端点切片测试。
 */
@WebMvcTest(PreferenceController.class)
class PreferenceControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private PreferenceParseService parseService;

    @Test
    void standaloneParseReturnsResultWithoutTripId() throws Exception {
        given(parseService.parse("轻松点，喜欢博物馆")).willReturn(
                new PreferencesParseResultDto("EASY", 150, 250, List.of("博物馆"), false));

        mockMvc.perform(post("/api/preferences/parse")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"轻松点，喜欢博物馆\"}"))
                .andExpect(status().isOk())
                .andExpect(header().exists("X-Trace-Id"))
                .andExpect(jsonPath("$.status").value(0))
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.pace").value("EASY"))
                .andExpect(jsonPath("$.data.budgetMin").value(150))
                .andExpect(jsonPath("$.data.budgetMax").value(250))
                .andExpect(jsonPath("$.data.tags[0]").value("博物馆"))
                .andExpect(jsonPath("$.data.degraded").value(false))
                .andExpect(jsonPath("$.traceId", not(emptyString())));
    }

    @Test
    void degradedResultStillReturns200() throws Exception {
        given(parseService.parse(anyString())).willReturn(
                new PreferencesParseResultDto(null, null, null, List.of(), true));

        mockMvc.perform(post("/api/preferences/parse")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"随便\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.pace").value(nullValue()))
                .andExpect(jsonPath("$.data.degraded").value(true));
    }

    @Test
    void blankTextReturns40001() throws Exception {
        mockMvc.perform(post("/api/preferences/parse")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(40001))
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.data").value(nullValue()));
    }
}
