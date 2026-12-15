package com.journey.api;

import com.journey.api.dto.HealthResp;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 健康检查五组件（阶段五 5.3，契约 v5.0.0）。
 *
 * <p>纯单元测试：直接构造 {@link HealthController}，用 mock 的 {@link JdbcTemplate}
 * 控制 DB 探测结果，不需要真实数据库。
 *
 * <p>覆盖口径：
 * <ul>
 *   <li>组件固定五键 {@code app/db/cache/amap/llm}</li>
 *   <li>外部 Key 未配置 → {@code UNCONFIGURED}，<b>但仍是 200</b></li>
 *   <li>缓存异常 → {@code DEGRADED}，<b>仍是 200</b></li>
 *   <li><b>db=DOWN → HTTP 503 + status 50301，且 data 仍带完整组件</b></li>
 *   <li>无 DataSource 的切片环境 → db 报 {@code UNCONFIGURED}，不崩</li>
 * </ul>
 */
class HealthComponentsTest {

    // ------------------------------------------------------------ 全 UP

    @Test
    void allComponentsUpWhenDbOkAndKeysConfigured() {
        HealthController controller = controller("amap-key", "llm-key", true, 1);

        ResponseEntity<com.journey.api.common.ApiResponse<HealthResp>> resp = controller.health();

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        HealthResp data = resp.getBody().data();
        assertThat(data.status()).isEqualTo("UP");
        assertThat(data.components()).containsOnlyKeys("app", "db", "cache", "amap", "llm");
        assertThat(data.components())
                .containsEntry("app", "UP")
                .containsEntry("db", "UP")
                .containsEntry("cache", "UP")
                .containsEntry("amap", "UP")
                .containsEntry("llm", "UP");
    }

    // ------------------------------------------------------------ 外部未配置不 503

    @Test
    void unconfiguredExternalKeysDoNotCause503() {
        HealthController controller = controller("", "", true, 1);

        ResponseEntity<com.journey.api.common.ApiResponse<HealthResp>> resp = controller.health();

        assertThat(resp.getStatusCode())
                .as("外部服务未配置属于正常降级，不应让探活失败")
                .isEqualTo(HttpStatus.OK);
        HealthResp data = resp.getBody().data();
        assertThat(data.components())
                .containsEntry("amap", "UNCONFIGURED")
                .containsEntry("llm", "UNCONFIGURED");
        assertThat(data.status()).isEqualTo("UP");
    }

    // ------------------------------------------------------------ 缓存降级不 503

    @Test
    void cacheDegradedDoesNotCause503() {
        HealthController controller = controller("amap-key", "llm-key", false, 1);

        ResponseEntity<com.journey.api.common.ApiResponse<HealthResp>> resp = controller.health();

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(resp.getBody().data().components())
                .containsEntry("cache", "DEGRADED");
    }

    // ------------------------------------------------------------ DB DOWN → 503

    @Test
    void dbDownReturns503WithComponentsInBody() {
        HealthController controller = controller("amap-key", "llm-key", true, null);

        ResponseEntity<com.journey.api.common.ApiResponse<HealthResp>> resp = controller.health();

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        var body = resp.getBody();
        assertThat(body.status()).as("契约：db=DOWN 时 status=50301").isEqualTo(50301);
        assertThat(body.success()).isFalse();
        assertThat(body.data())
                .as("503 时 data 仍须带完整 HealthData（契约要求）")
                .isNotNull();
        assertThat(body.data().components())
                .containsEntry("db", "DOWN")
                .containsEntry("app", "UP");
        assertThat(body.data().status()).isEqualTo("DOWN");
    }

    @Test
    void dbProbeExceptionTreatedAsDown() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(anyString(), eq(Integer.class)))
                .thenThrow(new RuntimeException("connection refused"));

        HealthController controller = build(provider(jdbc), "k", "k", () -> true);

        ResponseEntity<com.journey.api.common.ApiResponse<HealthResp>> resp = controller.health();

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(resp.getBody().data().components()).containsEntry("db", "DOWN");
    }

    // ------------------------------------------------------------ 切片兼容

    @Test
    void missingDataSourceReportsUnconfiguredInsteadOfFailing() {
        HealthController controller = build(provider(null), "", "", () -> true);

        ResponseEntity<com.journey.api.common.ApiResponse<HealthResp>> resp = controller.health();

        assertThat(resp.getStatusCode())
                .as("无 DataSource 的切片环境不应让 /health 崩掉")
                .isEqualTo(HttpStatus.OK);
        assertThat(resp.getBody().data().components())
                .containsEntry("db", "UNCONFIGURED");
    }

    // ------------------------------------------------------------ 工具

    /** 注意参数顺序：provider, amapKey, llmKey, probe。 */
    private static HealthController build(ObjectProvider<JdbcTemplate> provider,
                                          String amapKey, String llmKey,
                                          java.util.function.BooleanSupplier cacheHealthy) {
        HealthCacheProbe probe = cacheHealthy::getAsBoolean;
        return new HealthController("test", provider, amapKey, llmKey,
                providerOf(probe));
    }

    private static HealthController controller(String amapKey, String llmKey,
                                               boolean cacheHealthy, Integer selectOne) {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(anyString(), eq(Integer.class))).thenReturn(selectOne);
        HealthCacheProbe probe = () -> cacheHealthy;
        return new HealthController("test", provider(jdbc), amapKey, llmKey,
                providerOf(probe));
    }

    private static ObjectProvider<JdbcTemplate> provider(JdbcTemplate jdbc) {
        return new ObjectProvider<>() {
            @Override
            public JdbcTemplate getObject(Object... args) {
                return jdbc;
            }

            @Override
            public JdbcTemplate getIfAvailable() {
                return jdbc;
            }

            @Override
            public JdbcTemplate getIfUnique() {
                return jdbc;
            }
        };
    }

    private static ObjectProvider<HealthCacheProbe> providerOf(HealthCacheProbe probe) {
        return new ObjectProvider<>() {
            @Override
            public HealthCacheProbe getObject(Object... args) {
                return probe;
            }

            @Override
            public HealthCacheProbe getIfAvailable() {
                return probe;
            }

            @Override
            public HealthCacheProbe getIfUnique() {
                return probe;
            }
        };
    }
}