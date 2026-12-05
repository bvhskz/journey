package com.journey.api.filter;

import com.journey.api.common.TraceIdContext;
import com.journey.api.error.ErrorCode;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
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
 * 写接口邀请码校验骨架。阶段一 app.invite-code 为空时整体放行；
 * 配置邀请码后，POST/PUT/PATCH/DELETE 必须携带匹配的 X-Invite-Code。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class InviteCodeFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-Invite-Code";

    private static final Set<String> WRITE_METHODS = Set.of("POST", "PUT", "PATCH", "DELETE");

    private final String inviteCode;

    public InviteCodeFilter(@Value("${app.invite-code:}") String inviteCode) {
        this.inviteCode = inviteCode;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return inviteCode == null
                || inviteCode.isBlank()
                || !request.getRequestURI().startsWith("/api/")
                || !WRITE_METHODS.contains(request.getMethod());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String provided = request.getHeader(HEADER);
        if (provided != null && MessageDigest.isEqual(
                inviteCode.getBytes(StandardCharsets.UTF_8),
                provided.getBytes(StandardCharsets.UTF_8))) {
            filterChain.doFilter(request, response);
            return;
        }

        ErrorCode errorCode = provided == null || provided.isBlank()
                ? ErrorCode.UNAUTHORIZED
                : ErrorCode.FORBIDDEN;
        writeError(response, errorCode);
    }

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
