package com.journey.api.config;

import com.journey.api.common.TraceIdContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.Arrays;
import java.util.List;

@Configuration
public class CorsConfig implements WebMvcConfigurer {

    private final String[] allowedOrigins;

    public CorsConfig(@Value("${app.cors.allowed-origins:http://localhost:5173}") String allowedOrigins) {
        this.allowedOrigins = Arrays.stream(allowedOrigins.split(","))
                .map(String::trim)
                .filter(origin -> !origin.isEmpty())
                .toArray(String[]::new);
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/api/**")
                .allowedOrigins(allowedOrigins)
                .allowedMethods("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS")
                .allowedHeaders("*")
                .exposedHeaders(TraceIdContext.HEADER)
                .maxAge(3600);
    }

    /**
     * 给非 MVC 路径（Servlet Filter 直接写出的 401/403/429 错误响应）补 CORS 头。
     *
     * <p>Spring MVC 的 CORS 头只在进入 DispatcherServlet 后由 HandlerMapping 添加；
     * {@code InviteCodeFilter} / {@code InboundRateLimitFilter} 在 MVC 之前提前返回时，
     * 浏览器会因缺少 {@code Access-Control-Allow-Origin} 把 401/403 当成网络错误，
     * 无法触发前端的邀请码弹窗或 429 退避逻辑。
     */
    public void applyErrorResponseHeaders(HttpServletRequest request, HttpServletResponse response) {
        String origin = request.getHeader("Origin");
        if (origin == null || origin.isBlank()) {
            return;
        }
        List<String> allowed = Arrays.asList(allowedOrigins);
        if (!allowed.contains("*") && !allowed.contains(origin)) {
            return;
        }
        response.setHeader("Access-Control-Allow-Origin", allowed.contains("*") ? "*" : origin);
        response.addHeader("Vary", "Origin");
        response.setHeader("Access-Control-Expose-Headers", TraceIdContext.HEADER);
    }
}
