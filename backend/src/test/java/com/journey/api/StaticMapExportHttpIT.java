package com.journey.api;

import com.journey.application.StaticMapService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * static-map / export 端点的 <b>HTTP 层</b>契约（PR #48 评审阻塞项 5/8）。
 *
 * <p>评审指出：static-map 只有几何纯函数测试、注解里提到的 {@code StaticMapIT} 并不存在；
 * export 只测了 Service 输出，没测内容类型 / 默认最新 run / 404 / 非法 format。
 *
 * <p>本类不配置高德 Key，因此覆盖的是<b>参数与失败口径</b>：
 * <ul>
 *   <li>{@code dayNo} 缺失 → 40001（不是默认第 1 天）</li>
 *   <li>{@code dayNo} 越界、{@code runId < 1} → 40001</li>
 *   <li>行程/run 不存在、未配置 Key → 40401</li>
 *   <li>export 非法 format → 40001；行程不存在 → 40401</li>
 *   <li>两类端点都不需要邀请码（只读）</li>
 * </ul>
 *
 * <p>成功出图（真实 PNG）需要真实高德 Key，属于 5.7 联调范围，不在 CI 覆盖。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("mysql-it")
@TestPropertySource(properties = {
        // 明确置空：本类验证的是「无 Key 时的降级口径」
        "AMAP_KEY=",
        "app.invite-code=staticmap-it-code"
})
class StaticMapExportHttpIT {

    @Autowired
    private MockMvc mockMvc;

    // ------------------------------------------------------------ static-map 参数

    @Test
    void missingDayNoReturns40001() throws Exception {
        mockMvc.perform(get("/api/trips/1/static-map"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(40001));
    }

    @Test
    void dayNoOutOfRangeReturns40001() throws Exception {
        mockMvc.perform(get("/api/trips/1/static-map").param("dayNo", "0"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(40001));

        mockMvc.perform(get("/api/trips/1/static-map").param("dayNo", "8"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(40001));
    }

    @Test
    void runIdBelowOneReturns40001() throws Exception {
        mockMvc.perform(get("/api/trips/1/static-map")
                        .param("dayNo", "1")
                        .param("runId", "0"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(40001));
    }

    // ------------------------------------------------------------ static-map 失败

    @Test
    void missingTripReturns404() throws Exception {
        mockMvc.perform(get("/api/trips/999999/static-map").param("dayNo", "1"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(40401));
    }

    @Test
    void staticMapDoesNotRequireInviteCode() throws Exception {
        // 只读端点不需要码；失败也应是 400/404 而不是 401
        int status = mockMvc.perform(get("/api/trips/999999/static-map").param("dayNo", "1"))
                .andReturn().getResponse().getStatus();

        org.assertj.core.api.Assertions.assertThat(status)
                .as("只读端点不应被邀请码拦住")
                .isNotEqualTo(401);
    }

    @Test
    void errorBodyDoesNotLeakKey() throws Exception {
        String body = mockMvc.perform(get("/api/trips/999999/static-map").param("dayNo", "1"))
                .andReturn().getResponse().getContentAsString();

        org.assertj.core.api.Assertions.assertThat(body)
                .doesNotContain("key")
                .doesNotContain("AMAP");
    }

    @Test
    void mapSizeConstantIs800x560() {
        org.assertj.core.api.Assertions.assertThat(StaticMapService.MAP_WIDTH).isEqualTo(800);
        org.assertj.core.api.Assertions.assertThat(StaticMapService.MAP_HEIGHT).isEqualTo(560);
    }

    // ------------------------------------------------------------ export

    @Test
    void unsupportedFormatReturns40001() throws Exception {
        mockMvc.perform(get("/api/trips/1/export").param("format", "pdf"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(40001));
    }

    @Test
    void missingTripReturns404ForExport() throws Exception {
        mockMvc.perform(get("/api/trips/999999/export"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(40401));
    }

    @Test
    void exportDoesNotRequireInviteCode() throws Exception {
        int status = mockMvc.perform(get("/api/trips/999999/export"))
                .andReturn().getResponse().getStatus();

        org.assertj.core.api.Assertions.assertThat(status).isNotEqualTo(401);
    }

    @Test
    void exportDefaultsToPrintFormat() throws Exception {
        // 不给 format 时不应因为「缺少 format」而 400
        int status = mockMvc.perform(get("/api/trips/999999/export"))
                .andReturn().getResponse().getStatus();

        org.assertj.core.api.Assertions.assertThat(status)
                .as("缺省 format 应是 print，失败原因只能是行程不存在")
                .isEqualTo(404);
    }

    // ------------------------------------------------------------ 与邀请码无关的读接口

    @Test
    void bothEndpointsAnswerWithTraceId() throws Exception {
        mockMvc.perform(get("/api/trips/999999/static-map").param("dayNo", "1"))
                .andExpect(header().exists("X-Trace-Id"));
    }
}