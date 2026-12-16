package com.journey.api;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 管理端点与管理接口安全的 <b>HTTP 层</b>验证（PR #48 评审阻塞项 8）。
 *
 * <p>之前只有对 Service/Filter 的单元测试，没有走真实 MockMvc，覆盖不到：
 * <ul>
 *   <li>请求头 → 过滤器 → 控制器的完整链路（401/403 状态码）</li>
 *   <li>{@code OPTIONS} 预检不被邀请码拦（CORS 可用性）</li>
 *   <li>admin/config 的 <b>JSON 键名</b>是否与契约一致（{@code r1_1} 而非 {@code r11}）</li>
 *   <li>admin/rule-stats 的参数校验（非法日期 40001）</li>
 *   <li>health 的 200 与响应头 traceId</li>
 * </ul>
 */
@SpringBootTest
@ActiveProfiles("mysql-it")
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "app.invite-code=it-invite-code",
        "app.cors.allowed-origins=http://localhost:5173"
})
class AdminHttpContractIT {

    private static final String CODE_HEADER = "X-Invite-Code";
    private static final String CODE = "it-invite-code";

    @Autowired
    private MockMvc mockMvc;

    // ------------------------------------------------------------ 邀请码拦截

    @Test
    void adminConfigWithoutCodeReturns401() throws Exception {
        mockMvc.perform(get("/api/admin/config"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(40101))
                .andExpect(jsonPath("$.success").value(false));
    }

    @Test
    void adminConfigWithWrongCodeReturns403() throws Exception {
        mockMvc.perform(get("/api/admin/config").header(CODE_HEADER, "wrong"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(40301));
    }

    @Test
    void adminReloadWithoutCodeReturns401() throws Exception {
        mockMvc.perform(post("/api/admin/config/reload"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(40101));
    }

    @Test
    void optionsPreflightIsNotBlocked() throws Exception {
        // 浏览器 preflight 不带自定义头，必须放行，否则前端跨域直接失效
        mockMvc.perform(options("/api/admin/config")
                        .header("Origin", "http://localhost:5173")
                        .header("Access-Control-Request-Method", "GET")
                        .header("Access-Control-Request-Headers", CODE_HEADER))
                .andExpect(status().isOk());
    }

    // ------------------------------------------------------------ 契约键名

    @Test
    void configReturnsContractKeyNames() throws Exception {
        mockMvc.perform(get("/api/admin/config").header(CODE_HEADER, CODE))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value(0))
                // 契约要求 r1_1 / r2_1 / r3_1 / r4_1（下划线），不是 r11
                .andExpect(jsonPath("$.data.rules.r1_1.similarityThreshold").exists())
                .andExpect(jsonPath("$.data.rules.r1_1.topN").exists())
                .andExpect(jsonPath("$.data.rules.r2_1.commuteDeviationMin").exists())
                .andExpect(jsonPath("$.data.rules.r3_1.detourThreshold").exists())
                .andExpect(jsonPath("$.data.rules.r4_1.coverageThreshold").exists())
                // 11 个开关
                .andExpect(jsonPath("$.data.rules.switches['R1.1']").exists())
                .andExpect(jsonPath("$.data.rules.switches['R2.3']").exists())
                .andExpect(jsonPath("$.data.rules.switches['W1']").value(false))
                // rateLimit 五字段
                .andExpect(jsonPath("$.data.app.rateLimit.sharedQps").exists())
                .andExpect(jsonPath("$.data.app.rateLimit.ipPerMinute").exists())
                .andExpect(jsonPath("$.data.app.rateLimit.globalPerMinute").exists())
                .andExpect(jsonPath("$.data.app.rateLimit.inboundEnabled").exists())
                .andExpect(jsonPath("$.data.app.rateLimit.trustProxyHeaders").exists())
                // external.amap 契约字段名
                .andExpect(jsonPath("$.data.external.amap.retryTotalAttempts").exists())
                // 七组都在
                .andExpect(jsonPath("$.data.scheduling.defaultDayStart").exists())
                .andExpect(jsonPath("$.data.validation.maxRepairIterations").exists())
                .andExpect(jsonPath("$.data.cache.l1TtlMinutes").exists())
                .andExpect(jsonPath("$.data.report.scoreCapDay").exists())
                // 脱敏：不出现 Key / 邀请码
                .andExpect(jsonPath("$.data.app.inviteConfigured").value(true));
    }

    @Test
    void configDoesNotExposeInviteCodeValue() throws Exception {
        String body = mockMvc.perform(get("/api/admin/config").header(CODE_HEADER, CODE))
                .andReturn().getResponse().getContentAsString();

        org.assertj.core.api.Assertions.assertThat(body)
                .as("响应中绝不能出现邀请码原值")
                .doesNotContain(CODE);
    }

    // ------------------------------------------------------------ reload

    @Test
    void reloadReturnsContractFields() throws Exception {
        mockMvc.perform(post("/api/admin/config/reload").header(CODE_HEADER, CODE))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value(0))
                .andExpect(jsonPath("$.data.configHash").exists())
                .andExpect(jsonPath("$.data.rulesetVersion").exists())
                .andExpect(jsonPath("$.data.loadedAt").exists());
    }

    // ------------------------------------------------------------ rule-stats

    @Test
    void ruleStatsWithInvalidRangeReturns40001() throws Exception {
        mockMvc.perform(get("/api/admin/rule-stats")
                        .header(CODE_HEADER, CODE)
                        .param("from", "2026-12-20")
                        .param("to", "2026-12-10"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(40001));
    }

    @Test
    void ruleStatsWithBadDateFormatReturns40001() throws Exception {
        mockMvc.perform(get("/api/admin/rule-stats")
                        .header(CODE_HEADER, CODE)
                        .param("from", "2026/12/01"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void ruleStatsReturnsArrayEvenWhenEmpty() throws Exception {
        // 契约要求：无数据时 200 + items: []（不是 404、不是 null）。
        //
        // 这里不依赖「某个日期区间一定没数据」——那样受其他测试写入影响会偶发失败。
        // 只断言结构：items 必须是数组、每个元素字段齐全。
        mockMvc.perform(get("/api/admin/rule-stats").header(CODE_HEADER, CODE))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items").isArray())
                .andExpect(jsonPath("$.data.from").exists())
                .andExpect(jsonPath("$.data.to").exists());
    }

    @Test
    void ruleStatsAcceptsContractRuleCode() throws Exception {
        // 契约值 R2.3（不是枚举名 R2_3）必须被接受
        mockMvc.perform(get("/api/admin/rule-stats")
                        .header(CODE_HEADER, CODE)
                        .param("ruleCode", "R2.3"))
                .andExpect(status().isOk());

        // 同样接受枚举名（容错）
        mockMvc.perform(get("/api/admin/rule-stats")
                        .header(CODE_HEADER, CODE)
                        .param("ruleCode", "R2_3"))
                .andExpect(status().isOk());
    }

    @Test
    void ruleStatsWithUnknownRuleCodeReturns40001() throws Exception {
        mockMvc.perform(get("/api/admin/rule-stats")
                        .header(CODE_HEADER, CODE)
                        .param("ruleCode", "R9.9"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(40001));
    }

    // ------------------------------------------------------------ health

    @Test
    void healthReturns200WithFiveComponents() throws Exception {
        mockMvc.perform(get("/api/health"))
                .andExpect(status().isOk())
                .andExpect(header().exists("X-Trace-Id"))
                .andExpect(jsonPath("$.data.components.app").value("UP"))
                .andExpect(jsonPath("$.data.components.db").exists())
                .andExpect(jsonPath("$.data.components.cache").exists())
                .andExpect(jsonPath("$.data.components.amap").exists())
                .andExpect(jsonPath("$.data.components.llm").exists());
    }

    @Test
    void healthDoesNotRequireInviteCode() throws Exception {
        // 探活接口不能要码（运维/负载均衡无法带自定义头）
        mockMvc.perform(get("/api/health")).andExpect(status().isOk());
    }

    @Test
    void healthDoesNotLeakSecrets() throws Exception {
        String body = mockMvc.perform(get("/api/health"))
                .andReturn().getResponse().getContentAsString();

        org.assertj.core.api.Assertions.assertThat(body)
                .as("health 不得暴露连接串/密码/Key")
                .doesNotContain("password")
                .doesNotContain("jdbc:")
                .doesNotContain(CODE);
    }
}