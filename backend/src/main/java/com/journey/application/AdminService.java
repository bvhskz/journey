package com.journey.application;

import com.journey.api.dto.AdminConfigResp;
import com.journey.api.dto.AdminDtos.AdminRuleStatsItem;
import com.journey.api.dto.AdminDtos.AdminRuleStatsResp;
import com.journey.domain.enums.FindingLevel;
import com.journey.domain.enums.RuleCode;
import com.journey.domain.validation.engine.EngineConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 管理接口的服务层（阶段五 5.3）。
 *
 * <p>职责：
 * <ul>
 *   <li>把 {@link ConfigService} 的生效值组装成 {@code AdminConfigResp}（七组、脱敏）</li>
 *   <li>触发配置重载（{@link ConfigService#reload()}，失败原样上抛 → 50001）</li>
 *   <li>按区间聚合规则命中统计（{@code validation_run} × {@code validation_finding}）</li>
 * </ul>
 *
 * <p><b>脱敏硬约束</b>：本类<b>不读取也不返回</b>邀请码 / 高德 Key / 大模型 Key 的原值，
 * 只用 {@code isBlank()} 判断「是否已配置」并返回布尔。
 */
@Service
public class AdminService {

    private static final Logger log = LoggerFactory.getLogger(AdminService.class);

    /** rule-stats 缺省区间跨度（天）。契约未规定，此处取近 7 天（含今天）。 */
    private static final int DEFAULT_STATS_DAYS = 7;

    private final ConfigService configService;
    private final RateLimitProperties rateLimitProperties;
    private final JdbcTemplate jdbc;
    private final Environment environment;

    /** 仅用于「是否已配置」判断，绝不返回原值。 */
    private final String inviteCode;
    private final String amapKey;
    private final String llmKey;
    private final List<String> corsAllowedOrigins;

    public AdminService(ConfigService configService,
                        RateLimitProperties rateLimitProperties,
                        JdbcTemplate jdbc,
                        Environment environment,
                        @Value("${app.invite-code:}") String inviteCode,
                        @Value("${app.amap-key:}") String amapKey,
                        @Value("${app.llm-key:}") String llmKey,
                        @Value("${app.cors.allowed-origins:http://localhost:5173}")
                        List<String> corsAllowedOrigins) {
        this.configService = configService;
        this.rateLimitProperties = rateLimitProperties;
        this.jdbc = jdbc;
        this.environment = environment;
        this.inviteCode = inviteCode;
        this.amapKey = amapKey;
        this.llmKey = llmKey;
        this.corsAllowedOrigins = corsAllowedOrigins == null ? List.of() : corsAllowedOrigins;
    }

    // ------------------------------------------------------------ config

    /** 当前生效配置（七组，脱敏）。 */
    public AdminConfigResp currentConfig() {
        EngineConfig c = configService.effective();
        Map<String, Boolean> switches = switchesOf(c);

        return new AdminConfigResp(
                configService.rulesetVersion(),
                configService.configHash(),
                toOffset(configService.loadedAt()),
                new AdminConfigResp.AdminAppConfig(
                        !isBlank(inviteCode),
                        corsAllowedOrigins,
                        new AdminConfigResp.AdminRateLimitConfig(
                                rateLimitProperties.getIpPerMinute(),
                                rateLimitProperties.getGlobalPerMinute(),
                                0, 0)),
                new AdminConfigResp.AdminRulesConfig(
                        new AdminConfigResp.AdminR11Config(c.similarityThreshold(), 3),
                        new AdminConfigResp.AdminR21Config(c.commuteDeviationThreshold()),
                        new AdminConfigResp.AdminR31Config(c.detourThreshold()),
                        new AdminConfigResp.AdminR41Config(c.coverageThreshold()),
                        new AdminConfigResp.AdminPaceBudgetHours(
                                c.easyBudgetMinutes() / 60,
                                c.standardBudgetMinutes() / 60,
                                c.compactBudgetMinutes() / 60),
                        c.fallbackDurationMin(),
                        c.defaultBufferMin(),
                        c.maxItemsPerDay(),
                        c.maxDays(),
                        switches),
                new AdminConfigResp.AdminSchedulingConfig(c.defaultDayStart(), defaultTransportMode()),
                new AdminConfigResp.AdminValidationConfig(maxRepairIterations(),
                        idempotencyWindowSeconds()),
                new AdminConfigResp.AdminCacheConfig(l1TtlMinutes(), l1MaxSize(),
                        negativeTtlMinutes()),
                new AdminConfigResp.AdminExternalConfig(
                        new AdminConfigResp.AdminExternalAmapConfig(
                                amapTimeoutSeconds(), amapRetry(), !isBlank(amapKey)),
                        new AdminConfigResp.AdminExternalLlmConfig(
                                llmTimeoutSeconds(), llmFallbackTemplate(), !isBlank(llmKey))),
                new AdminConfigResp.AdminReportConfig(scoreCapDay(), scoreCapTrip()));
    }

    /**
     * 重载配置。
     *
     * <p>失败（读取/校验异常）原样上抛，由 {@code GlobalExceptionHandler} 或控制器映射成 50001；
     * <b>旧配置与旧 configHash 保持不变</b>。
     */
    public ConfigService.ReloadResult reload() {
        ConfigService.ReloadResult result = configService.reload();
        log.info("Admin reload: changed={}, newHash={}", result.changed(), result.configHash());
        return result;
    }

    // ------------------------------------------------------------ rule-stats

    /**
     * 规则命中统计。
     *
     * <p><b>聚合口径</b>（交接文档 §rule-stats 同步说明）：
     * <ul>
     *   <li>时间过滤：{@code validation_run.created_at} ∈ [from 00:00, to 23:59:59.999]</li>
     *   <li>分组：{@code validation_finding.rule_code}</li>
     *   <li>{@code runCount}：命中该规则的<b>去重 run 数</b></li>
     *   <li>{@code hitCount}：该规则 finding 总数</li>
     *   <li>{@code failCount} / {@code warnCount}：按级计数</li>
     *   <li>{@code falsePositiveCount} / {@code avgLatencyMs}：当前无数据来源，恒为 null</li>
     * </ul>
     *
     * @param from 起始日期（含），null 表示「今天往前 {@value #DEFAULT_STATS_DAYS} 天」
     * @param to   结束日期（含），null 表示今天
     * @param ruleCode 规则码过滤（如 R2.3），null 表示全部
     */
    public AdminRuleStatsResp ruleStats(LocalDate from, LocalDate to, RuleCode ruleCode) {
        LocalDate end = to == null ? LocalDate.now() : to;
        LocalDate start = from == null ? end.minusDays(DEFAULT_STATS_DAYS - 1L) : from;

        if (start.isAfter(end)) {
            throw new com.journey.api.error.BizException(
                    com.journey.api.error.ErrorCode.BAD_REQUEST, "日期区间无效：from 晚于 to");
        }

        StringBuilder sql = new StringBuilder(
                "SELECT f.rule_code, "
                        + "COUNT(DISTINCT r.id) AS run_count, "
                        + "COUNT(*) AS hit_count, "
                        + "SUM(CASE WHEN f.level = 'FAIL' THEN 1 ELSE 0 END) AS fail_count, "
                        + "SUM(CASE WHEN f.level = 'WARN' THEN 1 ELSE 0 END) AS warn_count "
                        + "FROM validation_finding f "
                        + "JOIN validation_run r ON r.id = f.run_id "
                        + "WHERE r.created_at >= ? AND r.created_at < ? ");
        List<Object> args = new ArrayList<>();
        args.add(start.atStartOfDay());
        args.add(end.plusDays(1).atStartOfDay());
        if (ruleCode != null) {
            sql.append("AND f.rule_code = ? ");
            args.add(ruleCode.name());
        }
        sql.append("GROUP BY f.rule_code ORDER BY f.rule_code");

        List<AdminRuleStatsItem> items = jdbc.query(sql.toString(), (rs, i) -> {
            String code = rs.getString("rule_code");
            // 库里存的是契约字符串（R2.3），按枚举还原成契约值输出
            String contractCode = toContractCode(code);
            return new AdminRuleStatsItem(
                    contractCode,
                    rs.getLong("run_count"),
                    rs.getLong("hit_count"),
                    rs.getLong("fail_count"),
                    rs.getLong("warn_count"),
                    null,
                    null);
        }, args.toArray());

        return new AdminRuleStatsResp(start.toString(), end.toString(), items);
    }

    // ------------------------------------------------------------ 取值助手

    /** 11 个开关的完整映射（含 W1）。 */
    private static Map<String, Boolean> switchesOf(EngineConfig c) {
        Map<String, Boolean> m = new LinkedHashMap<>();
        m.put("R1.1", c.ruleR11Enabled());
        m.put("R1.2", c.ruleR12Enabled());
        m.put("R2.1", c.ruleR21Enabled());
        m.put("R2.2", c.ruleR22Enabled());
        m.put("R3.1", c.ruleR31Enabled());
        m.put("R3.2", c.ruleR32Enabled());
        m.put("R4.1", c.ruleR41Enabled());
        m.put("R4.2", c.ruleR42Enabled());
        m.put("W1", c.ruleW1Enabled());
        return m;
    }

    /** 库内 rule_code 可能是枚举名（R2_3）或契约值（R2.3），统一输出契约值。 */
    private static String toContractCode(String raw) {
        if (raw == null) {
            return "";
        }
        for (RuleCode code : RuleCode.values()) {
            if (code.getCode().equals(raw) || code.name().equals(raw)) {
                return code.getCode();
            }
        }
        return raw;
    }

    private int maxRepairIterations() {
        return envInt("journey.validation.max-repair-iterations", 3);
    }

    private int idempotencyWindowSeconds() {
        return envInt("journey.validation.idempotency-window-seconds", 10);
    }

    private int l1TtlMinutes() {
        return envInt("journey.cache.l1-ttl-minutes", 10);
    }

    private int l1MaxSize() {
        return envInt("journey.cache.l1-max-size", 1000);
    }

    private int negativeTtlMinutes() {
        return envInt("journey.cache.negative-ttl-minutes", 2);
    }

    private int amapTimeoutSeconds() {
        return envInt("journey.external.amap.timeout-seconds", 5);
    }

    private int amapRetry() {
        return envInt("journey.external.amap.retry", 3);
    }

    private int llmTimeoutSeconds() {
        return envInt("journey.external.llm.timeout-seconds", 30);
    }

    private boolean llmFallbackTemplate() {
        return environment.getProperty("journey.external.llm.fallback-template", Boolean.class, true);
    }

    private int scoreCapDay() {
        return envInt("journey.report.score-cap-day", 2);
    }

    private int scoreCapTrip() {
        return envInt("journey.report.score-cap-trip", 1);
    }

    private String defaultTransportMode() {
        return environment.getProperty("journey.scheduling.transport-mode", "TRANSIT");
    }

    private int envInt(String key, int fallback) {
        return environment.getProperty(key, Integer.class, fallback);
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    private static OffsetDateTime toOffset(java.time.LocalDateTime dt) {
        return dt == null ? null
                : dt.atZone(java.time.ZoneId.systemDefault()).toOffsetDateTime();
    }

    static boolean counted(FindingLevel level) {
        return level == FindingLevel.FAIL || level == FindingLevel.WARN;
    }
}