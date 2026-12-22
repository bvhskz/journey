package com.journey.api.filter;

import com.journey.api.common.TraceIdContext;
import com.journey.api.config.CorsConfig;
import com.journey.api.error.ErrorCode;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Set;

/**
 * 邀请码校验（阶段五 5.3 扩展为真开）。
 *
 * <h2>拦截范围</h2>
 * <ol>
 *   <li><b>写接口</b>：{@code POST/PUT/PATCH/DELETE /api/**}，须带匹配的 {@code X-Invite-Code}</li>
 *   <li><b>管理接口</b>：{@code /api/admin/**} 的<b>全部方法（含 GET）</b>——
 *       管理接口即使只读也不允许匿名访问</li>
 * </ol>
 *
 * <h2>OPTIONS 预检</h2>
 * <p>{@code OPTIONS} 一律放行，交给 {@code CorsConfig} 处理：
 * 浏览器的 CORS preflight 不带自定义请求头，被过滤器拦成 401 会让整个前端跨域直接失效。
 *
 * <h2>空码</h2>
 * <p>{@code app.invite-code} 为空时放行，<b>仅用于本地开发</b>；
 * 演示与部署必须配置 {@code INVITE_CODE}（生产日志会 WARN 提示）。
 *
 * <h2>安全细节</h2>
 * <ul>
 *   <li>比较用 {@link MessageDigest#isEqual}（常量时间），避免时序侧信道</li>
 *   <li><b>不记录请求头值</b>、<b>不回显邀请码</b>，错误体只有错误码与 traceId</li>
 * </ul>
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class InviteCodeFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-Invite-Code";

    private static final Set<String> WRITE_METHODS = Set.of("POST", "PUT", "PATCH", "DELETE");
    private static final String API_PREFIX = "/api/";
    private static final String ADMIN_PREFIX = "/api/admin";

    private final String inviteCode;
    private final CorsConfig corsConfig;

    /** 测试兼容构造（不补 CORS 头）。 */
    public InviteCodeFilter(String inviteCode) {
        this(inviteCode, null);
    }

    @Autowired
    public InviteCodeFilter(@Value("${app.invite-code:}") String inviteCode, CorsConfig corsConfig) {
        this.inviteCode = inviteCode;
        this.corsConfig = corsConfig;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        // 空码：本地开发放行（注释见类文档）
        if (inviteCode == null || inviteCode.isBlank()) {
            return true;
        }
        // CORS 预检放行：浏览器 preflight 不带自定义头
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true;
        }
        String uri = request.getRequestURI();
        if (uri == null || !uri.startsWith(API_PREFIX)) {
            return true;
        }
        // 管理接口：所有方法都要码
        if (uri.startsWith(ADMIN_PREFIX)) {
            return false;
        }
        // 其余 /api/**：只有写方法要码
        return !WRITE_METHODS.contains(request.getMethod());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String provided = request.getHeader(HEADER);
        if (provided != null && !provided.isEmpty() && MessageDigest.isEqual(
                inviteCode.getBytes(StandardCharsets.UTF_8),
                provided.getBytes(StandardCharsets.UTF_8))) {
            filterChain.doFilter(request, response);
            return;
        }

        ErrorCode errorCode = provided == null || provided.isBlank()
                ? ErrorCode.UNAUTHORIZED
                : ErrorCode.FORBIDDEN;
        if (corsConfig != null) {
            corsConfig.applyErrorResponseHeaders(request, response);
        }
        writeError(response, errorCode);
    }

    /**
     * 输出统一错误体 + traceId。
     *
     * <p><b>刻意不写任何请求头内容</b>：不 log、不回显，避免邀请码泄漏到日志或响应。
     */
    private void writeError(HttpServletResponse response, ErrorCode errorCode) throws IOException {
        response.setStatus(errorCode.getHttpStatus().value());
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType("application/json");
        String traceId = TraceIdContext.current();
        String body = "{"
                + "\"status\":" + errorCode.getCode() + ","
                + "\"message\":\"" + errorCode.getMessage() + "\","
                + "\"success\":false,"
                + "\"data\":null,"
                + "\"traceId\":\"" + (traceId == null ? "" : traceId) + "\""
                + "}";
        response.getWriter().write(body);
    }
}