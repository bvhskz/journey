package com.journey.api;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * CORS 白名单与预检的 <b>HTTP 层</b>验证（PR #48 评审：全仓无任何 CORS 测试）。
 *
 * <p>覆盖：白名单允许 / 非白名单拒绝、preflight 允许的方法与头、
 * <b>{@code X-Invite-Code} 必须放行</b>、<b>{@code X-Trace-Id} 必须暴露</b>。
 *
 * <p>为什么重要：浏览器 preflight 不带自定义请求头，如果 {@code InviteCodeFilter}
 * 把 OPTIONS 拦成 401，前端所有跨域写请求都会失效；若 {@code X-Invite-Code}
 * 不在 allowedHeaders，浏览器会直接拒绝发送。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("mysql-it")
@TestPropertySource(properties = {
        "app.invite-code=cors-it-code",
        "app.cors.allowed-origins=http://localhost:5173,https://example.test"
})
class CorsContractIT {

    private static final String ALLOWED = "http://localhost:5173";
    private static final String ALLOWED_2 = "https://example.test";
    private static final String DISALLOWED = "https://evil.example.com";

    @Autowired
    private MockMvc mockMvc;

    // ------------------------------------------------------------ 白名单

    @Test
    void allowedOriginGetsAllowOriginHeader() throws Exception {
        mockMvc.perform(get("/api/health").header("Origin", ALLOWED))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", ALLOWED));
    }

    @Test
    void secondAllowedOriginAlsoWorks() throws Exception {
        mockMvc.perform(get("/api/health").header("Origin", ALLOWED_2))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", ALLOWED_2));
    }

    @Test
    void disallowedOriginGetsNoAllowOriginHeader() throws Exception {
        mockMvc.perform(get("/api/health").header("Origin", DISALLOWED))
                .andExpect(header().doesNotExist("Access-Control-Allow-Origin"));
    }

    // ------------------------------------------------------------ 预检

    @Test
    void preflightAllowsWriteMethodWithInviteCodeHeader() throws Exception {
        mockMvc.perform(options("/api/trips")
                        .header("Origin", ALLOWED)
                        .header("Access-Control-Request-Method", "POST")
                        .header("Access-Control-Request-Headers", "X-Invite-Code,Content-Type"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", ALLOWED));
    }

    @Test
    void preflightExposesTraceId() throws Exception {
        mockMvc.perform(options("/api/trips")
                        .header("Origin", ALLOWED)
                        .header("Access-Control-Request-Method", "GET"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Expose-Headers",
                        org.hamcrest.Matchers.containsString("X-Trace-Id")));
    }

    @Test
    void preflightForAdminEndpointNotBlockedByInviteCode() throws Exception {
        // 关键：admin 端点连 GET 都要码，但 OPTIONS 预检必须放行，
        // 否则浏览器拿不到 Allow 头，前端无法发任何 admin 请求。
        mockMvc.perform(options("/api/admin/config")
                        .header("Origin", ALLOWED)
                        .header("Access-Control-Request-Method", "GET")
                        .header("Access-Control-Request-Headers", "X-Invite-Code"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", ALLOWED));
    }

    @Test
    void preflightAllowsAllCommonMethods() throws Exception {
        for (String method : new String[]{"GET", "POST", "PUT", "PATCH", "DELETE"}) {
            mockMvc.perform(options("/api/trips/1")
                            .header("Origin", ALLOWED)
                            .header("Access-Control-Request-Method", method))
                    .andExpect(status().isOk());
        }
    }

    @Test
    void disallowedOriginPreflightRejected() throws Exception {
        int status = mockMvc.perform(options("/api/trips")
                        .header("Origin", DISALLOWED)
                        .header("Access-Control-Request-Method", "POST"))
                .andReturn().getResponse().getStatus();

        org.assertj.core.api.Assertions.assertThat(status)
                .as("非白名单来源的预检必须被拒绝（403）")
                .isEqualTo(403);
    }

    // ------------------------------------------------------------ 实际请求

    @Test
    void writeRequestStillNeedsInviteCodeDespiteCors() throws Exception {
        // CORS 放行不等于免邀请码：预检过了，真实写请求仍要码；
        // 且过滤器的 401 响应也必须带 ACAO，否则浏览器把它当成网络错误而无法弹邀请码输入框
        mockMvc.perform(post("/api/trips").header("Origin", ALLOWED))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("Access-Control-Allow-Origin", ALLOWED));
    }
}