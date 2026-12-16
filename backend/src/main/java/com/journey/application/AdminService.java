package com.journey.application;

import com.journey.api.dto.AdminConfigResp;
import com.journey.api.dto.AdminDtos.AdminRuleStatsItem;
import com.journey.api.dto.AdminDtos.AdminRuleStatsResp;
import com.journey.api.error.BizException;
import com.journey.api.error.ErrorCode;
import com.journey.domain.enums.RuleCode;
import com.journey.domain.map.PoiSearchService;
import com.journey.domain.validation.engine.EngineConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 管理接口的服务层（阶段五 5.3）。
 *
 * <h2>所有可调值的来源</h2>
 * <p><b>一律取自 {@link ConfigService}</b>，不再自己读 Environment——
 * 之前用 {@code environment.getProperty("journey.*")} 读的是 Spring Environment，
 * 而 {@code journey-default.yml} 并不在 Spring 的配置源里，导致
 * 「管理接口显示的值 ≠ 实际生效值」（PR #48 评审阻塞项 1）。
 *
 * <h2>密钥判断</h2>
 * <p>高德 / 大模型的「是否已配置」<b>与真实适配器同源</b>：
 * 适配器读环境变量 {@code AMAP_KEY} / {@code LLM_API_KEY}，这里也读同一来源
 * （PR #48 评审阻塞项 4：之前读 {@code app.amap-key} 与适配器不一致，
 * 真实配了 Key 也会显示 UNCONFIGURED）。
 *
 * <h2>脱敏</h2>
 * <p>只返回布尔与连接参数，<b>不返回任何密钥原值</b>。
 */
@Service
public class AdminService {

    private static final Logger log = LoggerFactory.getLogger(AdminService.class);

    /** rule-stats 缺省区间跨度（天），契约未规定，取近 7 天（含今天）。 */
    private static final int DEFAULT_STATS_DAYS = 7;

    private final ConfigService configService;
    private final RateLimitProperties rateLimitProperties;
    private final JdbcTemplate jdbc;
    private final ObjectProvider<PoiSearchService> poiSearchProvider;

    /** 与适配器同源：只用于 isBlank 判断，绝不返回原值。 */
    private final String inviteCode;
    private final String amapKey;
    private final String llmKey;
    private final List<String> corsAllowedOrigins;

    public AdminService(ConfigService configService,
                        RateLimitProperties rateLimitProperties,
                        JdbcTemplate jdbc,
                        ObjectProvider<PoiSearchService> poiSearchProvider,
                        @Value("${app.invite-code:}") String inviteCode,
                        @Value("${AMAP_KEY:}") String amapKey,
                        @Value("${LLM_API_KEY:}") String llmKey,
                        @Value("${app.cors.allowed-origins:http://localhost:5173}")
                        List<String> corsAllowedOrigins) {
        this.configService = configService;
        this.rateLimitProperties = rateLimitProperties;
        this.jdbc = jdbc;
        this.poiSearchProvider = poiSearchProvider;
        this.inviteCode = inviteCode;
        this.amapKey = amapKey;
        this.llmKey = llmKey;
        this.corsAllowedOrigins = corsAllowedOrigins == null ? List.of() : corsAllowedOrigins;
    }

    // ------------------------------------------------------------ config

    /** 当前生效配置（七组，脱敏），<b>全部值取自 ConfigService</b>。 */
    public AdminConfigResp currentConfig() {
        EngineConfig c = configService.effective();

        return new AdminConfigResp(
                configService.rulesetVersion(),
                configService.configHash(),
                toOffset(configService.loadedAt()),
                new AdminConfigResp.AdminAppConfig(
                        !isBlank(inviteCode),
                        corsAllowedOrigins,
                        new AdminConfigResp.AdminRateLimitConfig(
                                // 全部取自 RateLimitProperties，不再硬编码
                                // （PR #48 二次复审次阻塞项 5：RATE_LIMIT_* 覆盖后 Admin 返回的应是实际值）
                                (int) Math.round(rateLimitProperties.getSharedQps()),
                                rateLimitProperties.getIpPerMinute(),
                                rateLimitProperties.getGlobalPerMinute(),
                                rateLimitProperties.isInboundEnabled(),
                                rateLimitProperties.isTrustProxyHeaders())),
                new AdminConfigResp.AdminRulesConfig(
                        new AdminConfigResp.AdminR11Config(
                                c.similarityThreshold(), configService.r11TopN()),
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
                        switchesOf(c)),
                new AdminConfigResp.AdminSchedulingConfig(
                        c.defaultDayStart(), configService.defaultTransportMode()),
                new AdminConfigResp.AdminValidationConfig(
                        configService.maxRepairIterations(),
                        configService.idempotencyWindowSeconds()),
                new AdminConfigResp.AdminCacheConfig(
                        configService.l1TtlMinutes(),
                        configService.l1MaxSize(),
                        configService.negativeTtlMinutes()),
                new AdminConfigResp.AdminExternalConfig(
                        new AdminConfigResp.AdminExternalAmapConfig(
                                amapConfigured(),
                                configService.amapTimeoutSeconds(),
                                configService.amapRetryTotalAttempts()),
                        new AdminConfigResp.AdminExternalLlmConfig(
                                configService.llmTimeoutSeconds(),
                                configService.llmFallbackTemplate(),
                                !isBlank(llmKey))),
                new AdminConfigResp.AdminReportConfig(
                        configService.scoreCapDay(), configService.scoreCapTrip()));
    }

    /**
     * 高德是否已配置。
     *
     * <p>优先用真实适配器的 {@code available()}（唯一真相源），
     * 适配器不可用时回落到环境变量判断。
     */
    private boolean amapConfigured() {
        PoiSearchService poi = poiSearchProvider.getIfAvailable();
        if (poi != null) {
            try {
                return poi.available();
            } catch (RuntimeException ex) {
                log.debug("PoiSearchService.available() failed", ex);
            }
        }
        return !isBlank(amapKey);
    }

    /** 重载配置；失败原样上抛，旧配置与旧 hash 保留。 */
    public ConfigService.ReloadResult reload() {
        ConfigService.ReloadResult result = configService.reload();
        log.info("Admin reload: changed={}, newHash={}", result.changed(), result.configHash());
        return result;
    }

    // ------------------------------------------------------------ rule-stats

    /**
     * 规则命中统计。
     *
     * <p><b>聚合口径</b>：
     * <ul>
     *   <li>时间过滤：{@code validation_run.created_at} ∈ [from 00:00, to+1 00:00)</li>
     *   <li>分组：{@code validation_finding.rule_code}</li>
     *   <li>{@code runCount}：命中该规则的<b>去重 run 数</b></li>
     *   <li>{@code hitCount}：该规则 finding 总数；{@code failCount}/{@code warnCount} 按级</li>
     *   <li>{@code falsePositiveCount}/{@code avgLatencyMs}：无数据来源，恒为 null</li>
     * </ul>
     *
     * <p><b>ruleCode 过滤用契约值</b>（{@code R2.3} 而非枚举名 {@code R2_3}）：
     * 库里 {@code rule_code} 由 {@code RuleCodeConverter} 存的是 {@code getCode()}，
     * 传枚举名会查不到（PR #48 评审阻塞项 7）。
     */
    public AdminRuleStatsResp ruleStats(LocalDate from, LocalDate to, String ruleCode) {
        LocalDate end = to == null ? LocalDate.now() : to;
        LocalDate start = from == null ? end.minusDays(DEFAULT_STATS_DAYS - 1L) : from;

        if (start.isAfter(end)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "日期区间无效：from 晚于 to");
        }

        // 列名统一加反引号：`level` 在 MySQL 8 是保留字，
        // 不同 sql_mode（如 ANSI_QUOTES）下 CLI 能过、JDBC 会报 BadSqlGrammar。
        StringBuilder sql = new StringBuilder(
                "SELECT f.`rule_code`, "
                        + "COUNT(DISTINCT r.id) AS `run_count`, "
                        + "COUNT(*) AS `hit_count`, "
                        + "SUM(CASE WHEN f.`level` = 'FAIL' THEN 1 ELSE 0 END) AS `fail_count`, "
                        + "SUM(CASE WHEN f.`level` = 'WARN' THEN 1 ELSE 0 END) AS `warn_count` "
                        + "FROM `validation_finding` f "
                        + "JOIN `validation_run` r ON r.id = f.`run_id` "
                        + "WHERE r.`created_at` >= ? AND r.`created_at` < ? ");
        List<Object> args = new ArrayList<>();
        // 用 java.sql.Timestamp 而不是 LocalDateTime：
        // 个别 JDBC 驱动/连接池配置下 setObject(LocalDateTime) 会以未知类型绑定，
        // 表现为 BadSqlGrammar；Timestamp 是 datetime 列的通用绑定类型。
        args.add(java.sql.Timestamp.valueOf(start.atStartOfDay()));
        args.add(java.sql.Timestamp.valueOf(end.plusDays(1).atStartOfDay()));
        String code = normalizeRuleCode(ruleCode);
        if (code != null) {
            sql.append("AND f.`rule_code` = ? ");
            // 库内存的是契约值（R2.3）
            args.add(code);
        }
        sql.append("GROUP BY f.`rule_code` ORDER BY f.`rule_code`");

        // 用 (sql, RowMapper, Object[]) 的显式三参形式：
        // 传 args.toArray() 给 varargs 重载会绑定成「单个参数」，
        // 导致 2 个占位符只给 1 个值 → BadSqlGrammarException → 500。
        // 用 queryForList 而非 query(RowMapper)：
        // JdbcTemplate.query(String, RowMapper, Object...) 与
        // query(String, Object[], RowMapper) 两个重载在传 Object[] 时容易绑定错，
        // 表现为「占位符 2 个、实际只绑定 1 个」→ BadSqlGrammar。queryForList 没有歧义。
        List<AdminRuleStatsItem> items = new ArrayList<>();
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(sql.toString(), args.toArray());
            for (Map<String, Object> row : rows) {
                items.add(new AdminRuleStatsItem(
                        String.valueOf(row.get("rule_code")),
                        toLong(row.get("run_count")),
                        toLong(row.get("hit_count")),
                        toLong(row.get("fail_count")),
                        toLong(row.get("warn_count")),
                        null,
                        null));
            }
        } catch (org.springframework.dao.DataAccessException ex) {
            // 显式记录再转 50001：不让全局兜底把 SQL 问题掩盖成「服务器内部错误」
            log.error("rule-stats query failed (from={}, to={}, ruleCode={})",
                    start, end, ruleCode, ex);
            throw new BizException(ErrorCode.INTERNAL_ERROR, "规则统计查询失败");
        }

        return new AdminRuleStatsResp(start.toString(), end.toString(), items);
    }

    /**
     * 规则码归一化：接受契约值（{@code R2.3}）或枚举名（{@code R2_3}）。
     *
     * <p>非法值 → 40001（不是 500）。
     */
    private static String normalizeRuleCode(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String v = raw.trim();
        for (RuleCode rc : RuleCode.values()) {
            if (rc.getCode().equalsIgnoreCase(v) || rc.name().equalsIgnoreCase(v)) {
                return rc.getCode();
            }
        }
        throw new BizException(ErrorCode.BAD_REQUEST, "未知的规则码: " + raw);
    }

    // ------------------------------------------------------------ 工具

    /** 11 个开关（契约要求全集），均来自当前 EngineConfig。 */
    private static Map<String, Boolean> switchesOf(EngineConfig c) {
        Map<String, Boolean> m = new LinkedHashMap<>();
        m.put("R1.1", c.ruleR11Enabled());
        m.put("R1.2", c.ruleR12Enabled());
        m.put("R2.1", c.ruleR21Enabled());
        m.put("R2.2", c.ruleR22Enabled());
        m.put("R2.3", c.ruleR23Enabled());
        m.put("R2.4", c.ruleR24Enabled());
        m.put("R3.1", c.ruleR31Enabled());
        m.put("R3.2", c.ruleR32Enabled());
        m.put("R4.1", c.ruleR41Enabled());
        m.put("R4.2", c.ruleR42Enabled());
        m.put("W1", c.ruleW1Enabled());
        return m;
    }

    /** 聚合结果可能返回 BigDecimal/BigInteger，统一转 long。 */
    private static long toLong(Object v) {
        return v instanceof Number n ? n.longValue() : 0L;
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    private static OffsetDateTime toOffset(java.time.LocalDateTime dt) {
        return dt == null ? null : dt.atZone(ZoneId.systemDefault()).toOffsetDateTime();
    }
}