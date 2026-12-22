package com.journey.api;

import com.journey.api.config.CorsConfig;
import com.journey.api.filter.InviteCodeFilter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * 邀请码过滤器的安全边界（阶段五 5.3，评审重点关注项）。
 *
 * <p>覆盖口径：
 * <ul>
 *   <li>写接口：缺头 40101 / 错码 40301 / 正确放行</li>
 *   <li><b>管理接口 GET 也要码</b>（写接口之外的额外要求）</li>
 *   <li>OPTIONS 预检一律放行（否则浏览器跨域直接失效）</li>
 *   <li>空码仅本地开发放行</li>
 *   <li>错误响应<b>不回显邀请码</b></li>
 * </ul>
 */
class InviteCodeFilterTest {

    private static final String CODE = "secret-code-123";

    private final FilterChain chain = mock(FilterChain.class);

    // ------------------------------------------------------------ 写接口

    @Test
    void writeWithoutHeaderReturns401() throws Exception {
        InviteCodeFilter filter = new InviteCodeFilter(CODE);
        MockHttpServletRequest req = req("POST", "/api/trips");
        MockHttpServletResponse res = new MockHttpServletResponse();

        filter.doFilter(req, res, chain);

        assertThat(res.getStatus()).isEqualTo(401);
        assertThat(res.getContentAsString()).contains("\"status\":40101");
        verify(chain, never()).doFilter(any(), any());
    }

    @Test
    void writeWithWrongCodeReturns403() throws Exception {
        InviteCodeFilter filter = new InviteCodeFilter(CODE);
        MockHttpServletRequest req = req("POST", "/api/trips");
        req.addHeader(InviteCodeFilter.HEADER, "wrong");
        MockHttpServletResponse res = new MockHttpServletResponse();

        filter.doFilter(req, res, chain);

        assertThat(res.getStatus()).isEqualTo(403);
        assertThat(res.getContentAsString()).contains("\"status\":40301");
        verify(chain, never()).doFilter(any(), any());
    }

    @Test
    void writeWithCorrectCodePasses() throws Exception {
        InviteCodeFilter filter = new InviteCodeFilter(CODE);
        MockHttpServletRequest req = req("POST", "/api/trips");
        req.addHeader(InviteCodeFilter.HEADER, CODE);
        MockHttpServletResponse res = new MockHttpServletResponse();

        filter.doFilter(req, res, chain);

        verify(chain).doFilter(req, res);
        assertThat(res.getStatus()).isEqualTo(200);
    }

    @Test
    void readOnNormalApiDoesNotNeedCode() throws Exception {
        InviteCodeFilter filter = new InviteCodeFilter(CODE);
        MockHttpServletRequest req = req("GET", "/api/trips/1/report");
        MockHttpServletResponse res = new MockHttpServletResponse();

        filter.doFilter(req, res, chain);

        verify(chain).doFilter(req, res);
    }

    // ------------------------------------------------------------ 管理接口（关键）

    @Test
    void adminGetWithoutHeaderReturns401() throws Exception {
        InviteCodeFilter filter = new InviteCodeFilter(CODE);
        MockHttpServletRequest req = req("GET", "/api/admin/config");
        MockHttpServletResponse res = new MockHttpServletResponse();

        filter.doFilter(req, res, chain);

        assertThat(res.getStatus())
                .as("管理接口即使只读也必须带邀请码")
                .isEqualTo(401);
        assertThat(res.getContentAsString()).contains("\"status\":40101");
        verify(chain, never()).doFilter(any(), any());
    }

    @Test
    void adminPostWithoutHeaderReturns401() throws Exception {
        InviteCodeFilter filter = new InviteCodeFilter(CODE);
        MockHttpServletRequest req = req("POST", "/api/admin/config/reload");
        MockHttpServletResponse res = new MockHttpServletResponse();

        filter.doFilter(req, res, chain);

        assertThat(res.getStatus()).isEqualTo(401);
        verify(chain, never()).doFilter(any(), any());
    }

    @Test
    void adminGetWithCorrectCodePasses() throws Exception {
        InviteCodeFilter filter = new InviteCodeFilter(CODE);
        MockHttpServletRequest req = req("GET", "/api/admin/rule-stats");
        req.addHeader(InviteCodeFilter.HEADER, CODE);
        MockHttpServletResponse res = new MockHttpServletResponse();

        filter.doFilter(req, res, chain);

        verify(chain).doFilter(req, res);
    }

    // ------------------------------------------------------------ OPTIONS 预检

    @Test
    void optionsPreflightAlwaysPasses() throws Exception {
        InviteCodeFilter filter = new InviteCodeFilter(CODE);

        for (String uri : new String[]{"/api/trips", "/api/admin/config", "/api/poi/search"}) {
            MockHttpServletRequest req = req("OPTIONS", uri);
            MockHttpServletResponse res = new MockHttpServletResponse();
            FilterChain c = mock(FilterChain.class);

            filter.doFilter(req, res, c);

            verify(c).doFilter(req, res);
            assertThat(res.getStatus())
                    .as("OPTIONS %s 不应被邀请码过滤器拦成 401", uri)
                    .isEqualTo(200);
        }
    }

    // ------------------------------------------------------------ 空码与脱敏

    @Test
    void blankCodePassesEverything() throws Exception {
        InviteCodeFilter filter = new InviteCodeFilter("");
        MockHttpServletRequest req = req("POST", "/api/admin/config/reload");
        MockHttpServletResponse res = new MockHttpServletResponse();

        filter.doFilter(req, res, chain);

        verify(chain).doFilter(req, res);
    }

    @Test
    void errorResponseDoesNotEchoInviteCode() throws Exception {
        InviteCodeFilter filter = new InviteCodeFilter(CODE);
        MockHttpServletRequest req = req("POST", "/api/trips");
        req.addHeader(InviteCodeFilter.HEADER, "wrong-code-abc");
        MockHttpServletResponse res = new MockHttpServletResponse();

        filter.doFilter(req, res, chain);

        String body = res.getContentAsString();
        assertThat(body)
                .as("错误响应不得回显请求里的邀请码")
                .doesNotContain("wrong-code-abc")
                .doesNotContain(CODE);
        // 但必须带 traceId（统一错误体口径）
        assertThat(body).contains("\"traceId\"");
    }

    @Test
    void errorResponseCarriesCorsHeadersForAllowedOrigin() throws Exception {
        CorsConfig cors = new CorsConfig("http://localhost:5173,https://bvhskz.github.io");
        InviteCodeFilter filter = new InviteCodeFilter(CODE, cors);

        MockHttpServletRequest req = req("POST", "/api/trips");
        req.addHeader("Origin", "https://bvhskz.github.io");
        MockHttpServletResponse res = new MockHttpServletResponse();
        filter.doFilter(req, res, chain);

        assertThat(res.getStatus()).isEqualTo(401);
        assertThat(res.getHeader("Access-Control-Allow-Origin"))
                .isEqualTo("https://bvhskz.github.io");
        assertThat(res.getHeader("Access-Control-Expose-Headers")).contains("X-Trace-Id");

        MockHttpServletRequest bad = req("POST", "/api/trips");
        bad.addHeader("Origin", "https://evil.example.com");
        MockHttpServletResponse badRes = new MockHttpServletResponse();
        filter.doFilter(bad, badRes, chain);
        assertThat(badRes.getHeader("Access-Control-Allow-Origin")).isNull();
    }

    // ------------------------------------------------------------ 工具

    private static MockHttpServletRequest req(String method, String uri) {
        MockHttpServletRequest req = new MockHttpServletRequest(method, uri);
        req.setRequestURI(uri);
        return req;
    }
}