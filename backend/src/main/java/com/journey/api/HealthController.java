package com.journey.api;

import com.journey.api.common.ApiResponse;
import com.journey.api.dto.HealthResp;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 健康检查（阶段五 5.3 扩展为五组件，契约 v5.0.0）。
 *
 * <h2>组件口径</h2>
 * <table>
 *   <tr><th>组件</th><th>取值</th><th>触发 503</th></tr>
 *   <tr><td>{@code app}</td><td>恒 {@code UP}</td><td>否</td></tr>
 *   <tr><td>{@code db}</td><td>{@code SELECT 1} 成功 = UP；失败 = DOWN</td><td><b>是</b></td></tr>
 *   <tr><td>{@code cache}</td><td>L1 可用 = UP；异常 = DEGRADED</td><td>否</td></tr>
 *   <tr><td>{@code amap}</td><td>配了 Key = UP；未配 = UNCONFIGURED</td><td>否</td></tr>
 *   <tr><td>{@code llm}</td><td>配了 Key = UP；未配 = UNCONFIGURED</td><td>否</td></tr>
 * </table>
 *
 * <p><b>只有 {@code db=DOWN} 才返回 HTTP 503</b>（{@code HealthFailureResponse}，
 * {@code status=50301}，{@code data} 仍带完整 HealthData）——外部服务未配置
 * 属于正常降级（本地快照 provider），不应让探活失败。
 *
 * <h2>测试兼容</h2>
 * <p>{@link JdbcTemplate} 用 {@link ObjectProvider} 可选注入：
 * 无 DataSource 的切片测试（如某些 {@code @WebMvcTest}）里 db 报 {@code UNCONFIGURED}，
 * 上下文不会因为缺 Bean 起不来。
 *
 * <h2>密钥来源</h2>
 * <p><b>与真实适配器同源</b>：读 {@code AMAP_KEY} / {@code LLM_API_KEY} 环境变量，
 * 不是 {@code app.*} 属性——之前读错来源会导致「真实配了 Key 也显示 UNCONFIGURED」。
 *
 * <h2>安全</h2>
 * <p>不暴露密钥、DB 连接串、密码；只给状态枚举。
 */
@RestController
@RequestMapping("/api")
public class HealthController {

    private static final Logger log = LoggerFactory.getLogger(HealthController.class);

    private final String version;
    private final ObjectProvider<JdbcTemplate> jdbcProvider;
    private final boolean amapConfigured;
    private final boolean llmConfigured;
    private final ObjectProvider<HealthCacheProbe> cacheProbeProvider;

    public HealthController(@Value("${app.version:0.1.0}") String version,
                            ObjectProvider<JdbcTemplate> jdbcProvider,
                            @Value("${AMAP_KEY:}") String amapKey,
                            @Value("${LLM_API_KEY:}") String llmKey,
                            ObjectProvider<HealthCacheProbe> cacheProbeProvider) {
        this.version = version;
        this.jdbcProvider = jdbcProvider;
        this.amapConfigured = amapKey != null && !amapKey.isBlank();
        this.llmConfigured = llmKey != null && !llmKey.isBlank();
        this.cacheProbeProvider = cacheProbeProvider;
    }

    @GetMapping("/health")
    public ResponseEntity<ApiResponse<HealthResp>> health() {
        Map<String, String> components = new LinkedHashMap<>();
        components.put("app", "UP");
        components.put("db", probeDb());
        components.put("cache", probeCache());
        components.put("amap", amapConfigured ? "UP" : "UNCONFIGURED");
        components.put("llm", llmConfigured ? "UP" : "UNCONFIGURED");

        boolean dbDown = "DOWN".equals(components.get("db"));
        String overall = dbDown ? "DOWN" : "UP";
        HealthResp data = new HealthResp(overall, version, Instant.now(), components);

        if (dbDown) {
            // 503：HealthFailureResponse —— status=50301、data 仍带 HealthData
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(ApiResponse.fail(50301, "数据库不可用", data));
        }
        return ResponseEntity.ok(ApiResponse.ok(data));
    }

    /** 轻量 DB 探测：{@code SELECT 1}。无 DataSource 时报 UNCONFIGURED（切片测试兼容）。 */
    private String probeDb() {
        JdbcTemplate jdbc = jdbcProvider.getIfAvailable();
        if (jdbc == null) {
            return "UNCONFIGURED";
        }
        try {
            Integer one = jdbc.queryForObject("SELECT 1", Integer.class);
            return (one != null && one == 1) ? "UP" : "DOWN";
        } catch (RuntimeException ex) {
            log.warn("Health db probe failed: {}", ex.getClass().getSimpleName());
            return "DOWN";
        }
    }

    /** 缓存探测：L1 可用即 UP；异常降级 DEGRADED（不触发 503）。 */
    private String probeCache() {
        // 切片测试（@WebMvcTest）里可能没有探针 Bean —— 此时按 UP 处理，
        // 不能让「少了探针」把整个上下文搞崩。
        HealthCacheProbe probe = cacheProbeProvider.getIfAvailable();
        if (probe == null) {
            return "UP";
        }
        try {
            return probe.isHealthy() ? "UP" : "DEGRADED";
        } catch (RuntimeException ex) {
            log.warn("Health cache probe failed: {}", ex.getClass().getSimpleName());
            return "DEGRADED";
        }
    }
}