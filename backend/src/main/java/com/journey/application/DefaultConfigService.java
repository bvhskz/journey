package com.journey.application;

import com.journey.domain.validation.engine.EngineConfig;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.dataformat.yaml.YAMLMapper;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * {@link ConfigService} 默认实现：<b>七组配置全外置 + 热重载</b>（阶段五 5.3）。
 *
 * <h2>配置源（优先级从高到低）</h2>
 * <ol>
 *   <li>环境变量 / 属性 {@code JOURNEY_CONFIG_FILE} 指向的 YAML</li>
 *   <li>工作目录下的 {@code config/journey.yml}</li>
 *   <li>{@code classpath:/journey-default.yml}（随包发布的出厂默认）</li>
 *   <li>代码内 {@link EngineConfig#defaults()}（最终兜底，保证永不缺值）</li>
 * </ol>
 *
 * <p><b>不含任何密钥</b>：高德 Key / 大模型 Key / 邀请码只走环境变量，
 * 本类的配置响应只暴露 {@code configured} 布尔。
 *
 * <h2>为什么用 YAMLMapper 而不是 YamlPropertySourceLoader</h2>
 * <p>Spring 的属性源会把键按点号<b>扁平化</b>：{@code rules.switches.R1.1} 被拆成
 * {@code rules → switches → R1 → 1}，规则码 {@code R1.1} 的结构信息就丢了
 * （这正是 PR #48 评审阻塞项 2 的根因）。
 * 这里用 {@link YAMLMapper} <b>直接读成树</b>，原始键名完整保留。
 *
 * <h2>热重载语义</h2>
 * <ul>
 *   <li>{@link #reload()} 重新读取 → 校验 → <b>原子切换</b>；</li>
 *   <li>读取或校验失败<b>保留旧配置与旧 configHash</b>，抛 {@link ConfigLoadException}（端点映射 50001）；</li>
 *   <li>生效时机：下一次 validate / repair 开始时；已开始的任务用开始时的快照；</li>
 *   <li>历史报告读各自 run 的快照，不受影响。</li>
 * </ul>
 *
 * <p>线程安全：{@code volatile} 引用整体替换，读侧无锁。
 */
@Component
public class DefaultConfigService implements ConfigService {

    private static final Logger log = LoggerFactory.getLogger(DefaultConfigService.class);

    private static final String DEFAULTS_LOCATION = "/journey-default.yml";
    private static final String LOCAL_FILE = "config/journey.yml";

    /** 契约要求的 11 个开关（R2.3/R2.4 是阶段二本地规则，默认恒 true 且不可关）。 */
    private static final Set<String> ALL_SWITCHES = Set.of(
            "R1.1", "R1.2", "R2.1", "R2.2", "R2.3", "R2.4",
            "R3.1", "R3.2", "R4.1", "R4.2", "W1");

    /** 合法的交通方式（契约 TransportMode 枚举）。 */
    private static final Set<String> TRANSPORT_MODES = Set.of("WALKING", "DRIVING", "TRANSIT");

    private final ObjectMapper objectMapper;
    private final RuleProperties ruleProperties;
    private final String configFileOverride;

    /** 当前生效快照。整体替换，读侧无锁。 */
    private volatile Snapshot snapshot;

    @Autowired
    public DefaultConfigService(ObjectMapper objectMapper,
                                RuleProperties ruleProperties,
                                @Value("${journey.config-file:}") String configFileOverride) {
        this.objectMapper = objectMapper;
        this.ruleProperties = ruleProperties;
        this.configFileOverride = configFileOverride;
    }

    /** 测试用兼容构造：不带配置文件覆盖，构造即初始化。 */
    public DefaultConfigService(ObjectMapper objectMapper, RuleProperties ruleProperties) {
        this(objectMapper, ruleProperties, "");
        init();
    }

    @PostConstruct
    public void init() {
        this.snapshot = load();
        log.info("Config initialised from {}, configHash={}, rules={}",
                snapshot.source(), snapshot.configHash(), snapshot.engineConfig());
    }

    // ------------------------------------------------------------ 热重载

    @Override
    public synchronized ReloadResult reload() {
        Snapshot fresh = load();
        Snapshot old = this.snapshot;
        this.snapshot = fresh;
        log.info("Config reloaded: {} -> {} (source={})",
                old.configHash(), fresh.configHash(), fresh.source());
        return new ReloadResult(fresh.configHash(), fresh.rulesetVersion(), fresh.loadedAt(),
                !old.configHash().equals(fresh.configHash()));
    }

    @Override
    public String configSource() {
        return snapshot.source();
    }

    @Override
    public LocalDateTime loadedAt() {
        return snapshot.loadedAt();
    }

    // ------------------------------------------------------------ ConfigService

    @Override
    public String rulesetVersion() {
        return snapshot.rulesetVersion();
    }

    @Override
    public String configHash() {
        return snapshot.configHash();
    }

    @Override
    public EngineConfig effective() {
        return snapshot.engineConfig();
    }

    @Override
    public Map<String, Object> hashSpec() {
        return hashSpecOf(snapshot);
    }

    // ------------------------------------------------------------ 非 EngineConfig 生效值

    @Override
    public int maxRepairIterations() {
        return snapshot.maxRepairIterations();
    }

    @Override
    public int idempotencyWindowSeconds() {
        return snapshot.idempotencyWindowSeconds();
    }

    @Override
    public int l1TtlMinutes() {
        return snapshot.l1TtlMinutes();
    }

    @Override
    public int l1MaxSize() {
        return snapshot.l1MaxSize();
    }

    @Override
    public int negativeTtlMinutes() {
        return snapshot.negativeTtlMinutes();
    }

    @Override
    public int amapTimeoutSeconds() {
        return snapshot.amapTimeoutSeconds();
    }

    @Override
    public int amapRetryTotalAttempts() {
        return snapshot.amapRetryTotalAttempts();
    }

    @Override
    public int llmTimeoutSeconds() {
        return snapshot.llmTimeoutSeconds();
    }

    @Override
    public boolean llmFallbackTemplate() {
        return snapshot.llmFallbackTemplate();
    }

    @Override
    public int scoreCapDay() {
        return snapshot.scoreCapDay();
    }

    @Override
    public int scoreCapTrip() {
        return snapshot.scoreCapTrip();
    }

    @Override
    public String defaultTransportMode() {
        return snapshot.defaultTransportMode();
    }

    @Override
    public int r11TopN() {
        return snapshot.r11TopN();
    }

    // ------------------------------------------------------------ 加载与校验

    private Snapshot load() {
        JsonNode root = readConfigTree();
        Snapshot withoutHash = buildSnapshot(root);
        String hash = computeHashOf(withoutHash);
        return withoutHash.withConfigHash(hash);
    }

    private Snapshot buildSnapshot(JsonNode root) {
        EngineConfig engineConfig = buildEngineConfig(root);
        String transportMode = text(root, "scheduling.transport-mode", "TRANSIT").toUpperCase();
        if (!TRANSPORT_MODES.contains(transportMode)) {
            throw new ConfigLoadException(
                    "配置项 scheduling.transport-mode=" + transportMode
                            + " 非法，合法值：" + TRANSPORT_MODES);
        }
        String dayStart = text(root, "scheduling.default-day-start", "09:00");
        if (!dayStart.matches("^([01][0-9]|2[0-3]):[0-5][0-9]$")) {
            throw new ConfigLoadException(
                    "配置项 scheduling.default-day-start=" + dayStart + " 不是 HH:mm 格式");
        }

        return new Snapshot(
                engineConfig,
                dayStart,
                transportMode,
                integer(root, "validation.max-repair-iterations", 3, 1, 3),
                integer(root, "validation.idempotency-window-seconds", 10, 1, 3600),
                integer(root, "cache.l1-ttl-minutes", 60, 1, 1440),
                integer(root, "cache.l1-max-size", 2000, 1, 100000),
                integer(root, "cache.negative-ttl-minutes", 30, 1, 1440),
                integer(root, "external.amap.timeout-seconds", 5, 1, 60),
                integer(root, "external.amap.retry-total-attempts", 3, 1, 10),
                integer(root, "external.llm.timeout-seconds", 30, 1, 300),
                bool(root, "external.llm.fallback-template", true),
                integer(root, "report.score-cap-day", 2, 1, 100),
                integer(root, "report.score-cap-trip", 1, 1, 100),
                integer(root, "rules.r1_1.top-n", 3, 1, 20),
                sourceDescription(),
                LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS),
                "");
    }

    /**
     * 由配置树构建 {@link EngineConfig}。
     *
     * <p>缺省值 = {@link EngineConfig#defaults()}，即<b>不写 YAML 行为完全不变</b>。
     */
    EngineConfig buildEngineConfig(JsonNode root) {
        EngineConfig d = EngineConfig.defaults();
        Map<String, Boolean> switches = switchesFrom(root);

        String rulesetVersion = text(root, "rules.ruleset-version", d.rulesetVersion());

        return new EngineConfig(
                integer(root, "rules.pace-budget-hours.EASY",
                        d.easyBudgetMinutes() / 60, 1, 24) * 60,
                integer(root, "rules.pace-budget-hours.STANDARD",
                        d.standardBudgetMinutes() / 60, 1, 24) * 60,
                integer(root, "rules.pace-budget-hours.COMPACT",
                        d.compactBudgetMinutes() / 60, 1, 24) * 60,
                integer(root, "rules.buffer-min", d.defaultBufferMin(), 0, 120),
                integer(root, "rules.fallback-duration-min", d.fallbackDurationMin(), 1, 600),
                decimal(root, "rules.r3_1.detour-threshold", d.detourThreshold(), 1.0, 5.0),
                decimal(root, "rules.r4_1.coverage-threshold", d.coverageThreshold(), 0.0, 1.0),
                rulesetVersion,
                d.ruleVersion(),
                decimal(root, "rules.r1_1.similarity-threshold", d.similarityThreshold(), 0.0, 1.0),
                integer(root, "rules.r2_1.commute-deviation-min",
                        d.commuteDeviationThreshold(), 0, 120),
                switchValue(switches, "R1.1", d.ruleR11Enabled()),
                switchValue(switches, "R1.2", d.ruleR12Enabled()),
                switchValue(switches, "R2.1", d.ruleR21Enabled()),
                switchValue(switches, "R2.2", d.ruleR22Enabled()),
                switchValue(switches, "R3.1", d.ruleR31Enabled()),
                switchValue(switches, "R3.2", d.ruleR32Enabled()),
                switchValue(switches, "R4.1", d.ruleR41Enabled()),
                switchValue(switches, "R4.2", d.ruleR42Enabled()),
                switchValue(switches, "W1", d.ruleW1Enabled()),
                integer(root, "rules.max-items-per-day", d.maxItemsPerDay(), 1, 50),
                integer(root, "rules.max-days", d.maxDays(), 1, 7),
                text(root, "scheduling.default-day-start", d.defaultDayStart()));
    }

    /**
     * 读取 11 个规则开关。
     *
     * <p>优先级：YAML {@code rules.switches} &gt; Spring {@code rules.switches}（RuleProperties）&gt; 默认。
     * <b>YAML 里用 {@link YAMLMapper} 读成树，{@code R1.1} 这类带点的键名完整保留</b>
     * （改用属性源会被拆成 R1→1，见类注释）。
     *
     * <p>R2.3 / R2.4 是阶段二本地规则，契约虽列为开关，但关掉它们会让整个校验失去意义，
     * 这里 <b>恒定 true</b> 且不接受 YAML 覆盖（写了也会被日志提示忽略）。
     */
    /** 11 个规则码（含恒定的 R2.3/R2.4）。 */
    private static final List<String> SWITCH_CODES = List.of(
            "R1.1", "R1.2", "R2.1", "R2.2", "R2.3", "R2.4",
            "R3.1", "R3.2", "R4.1", "R4.2", "W1");

    /**
     * 读取 11 个规则开关。
     *
     * <h3>优先级（很重要，改之前先看 PR #48 二次复审阻塞项 1）</h3>
     * <pre>
     *   ① application.yml 的 rules.switches（经 RuleProperties 绑定）= 基线
     *   ② YAML 里【显式写出】的键                                 = 覆盖基线
     *   ③ 代码默认值                                              = 兜底
     * </pre>
     *
     * <p><b>为什么 YAML 必须压过 RuleProperties</b>：{@code application.yml} 固定写了
     * {@code rules.switches.R1.1=true} 等 4 项。若让 RuleProperties 覆盖 YAML，
     * 生产上通过 {@code config/journey.yml} 把 R1.1 设 false 会<b>完全不生效</b>
     * （上一版就是这个 bug）。反过来的代价只是「测试里不能用
     * {@code @TestPropertySource} 关开关」，用独立 profile 即可。
     *
     * <p>YAML 未写某键时沿用 {@code application.yml} 的值，所以
     * <b>不建外部配置文件时行为与改造前完全一致</b>。
     *
     * <p>R2.3 / R2.4 是阶段二本地规则，契约列为开关但恒定 true，YAML 写 false 会被忽略并告警。
     */
    Map<String, Boolean> switchesFrom(JsonNode root) {
        Map<String, Boolean> result = new LinkedHashMap<>();

        // ① 基线：application.yml 绑定的值（保持既有行为）
        if (ruleProperties != null && ruleProperties.getSwitches() != null) {
            for (String code : SWITCH_CODES) {
                Boolean v = ruleProperties.getSwitches().get(code);
                if (v != null) {
                    result.put(code, v);
                }
            }
        }

        // ② 外部 YAML 覆盖：只取显式写出的布尔值
        JsonNode node = root == null ? null : root.path("rules").path("switches");
        if (node != null && node.isObject()) {
            for (String name : node.propertyNames()) {
                JsonNode v = node.path(name);
                if (!v.isBoolean()) {
                    continue;
                }
                if ("R2.3".equals(name) || "R2.4".equals(name)) {
                    log.warn("Switch {} is fixed-on for local rules, ignoring YAML value", name);
                    continue;
                }
                result.put(name, v.booleanValue());
            }
        }

        // ③ R2.3 / R2.4 恒 true
        result.put("R2.3", true);
        result.put("R2.4", true);
        return result;
    }

    /** 开关取值：显式配置优先，否则用默认。 */
    static boolean switchValue(Map<String, Boolean> switches, String ruleCode, boolean fallback) {
        Boolean v = switches.get(ruleCode);
        return v == null ? fallback : v;
    }

    // ------------------------------------------------------------ 读取

    /**
     * 读配置树。
     *
     * <p>顺序：{@code JOURNEY_CONFIG_FILE} → 工作目录 {@code config/journey.yml} → classpath 出厂默认。
     * <b>指向的文件不存在或解析失败都抛异常</b>——那是配置错误，必须让 reload 失败，
     * 不能静默回落（评审：会导致「以为改了其实没改」）。
     * 只有<b>完全没配置外部文件</b>时才用 classpath 默认。
     */
    private JsonNode readConfigTree() {
        if (configFileOverride != null && !configFileOverride.isBlank()) {
            Path explicit = Paths.get(configFileOverride.trim()).toAbsolutePath();
            if (!Files.isReadable(explicit)) {
                throw new ConfigLoadException(
                        "JOURNEY_CONFIG_FILE 指向的文件不存在或不可读: " + explicit);
            }
            return readYaml(explicit);
        }
        Path local = Paths.get(LOCAL_FILE).toAbsolutePath();
        if (Files.exists(local)) {
            if (!Files.isReadable(local)) {
                throw new ConfigLoadException("配置文件不可读: " + local);
            }
            return readYaml(local);
        }
        // 出厂默认
        try (InputStream in = getClass().getResourceAsStream(DEFAULTS_LOCATION)) {
            if (in == null) {
                return objectMapper.readTree("{}");
            }
            YAMLMapper yaml = YAMLMapper.builder().build();
            return yaml.readTree(in);
        } catch (IOException | JacksonException ex) {
            throw new ConfigLoadException("读取出厂默认配置失败", ex);
        }
    }

    private JsonNode readYaml(Path path) {
        try (InputStream in = Files.newInputStream(path)) {
            YAMLMapper yaml = YAMLMapper.builder().build();
            return yaml.readTree(in);
        } catch (IOException | JacksonException ex) {
            throw new ConfigLoadException("解析配置文件失败: " + path, ex);
        }
    }

    private String sourceDescription() {
        if (configFileOverride != null && !configFileOverride.isBlank()) {
            return Paths.get(configFileOverride.trim()).toAbsolutePath().toString();
        }
        Path local = Paths.get(LOCAL_FILE).toAbsolutePath();
        return Files.exists(local) ? local.toString() : "classpath:" + DEFAULTS_LOCATION;
    }

    // ------------------------------------------------------------ 取值助手（类型错误必须报错）

    private static JsonNode node(JsonNode root, String dottedPath) {
        if (root == null) {
            return null;
        }
        JsonNode cur = root;
        for (String seg : dottedPath.split("\\.")) {
            if (cur == null) {
                return null;
            }
            cur = cur.path(seg);
        }
        return (cur == null || cur.isMissingNode() || cur.isNull()) ? null : cur;
    }

    /**
     * 取整数。
     *
     * <p><b>类型不符必须报错</b>（评审：原实现静默回落默认值，
     * {@code similarity-threshold: "abc"} 不报错，等于没校验）。
     */
    private static int integer(JsonNode root, String path, int fallback, int min, int max) {
        JsonNode n = node(root, path);
        int value;
        if (n == null) {
            value = fallback;
        } else if (n.isNumber()) {
            value = n.asInt();
        } else if (n.isString() && n.stringValue().trim().matches("-?\\d+")) {
            value = Integer.parseInt(n.stringValue().trim());
        } else {
            throw new ConfigLoadException("配置项 " + path + " 必须是整数，实际为: " + n);
        }
        if (value < min || value > max) {
            throw new ConfigLoadException(
                    "配置项 " + path + "=" + value + " 超出允许范围 [" + min + ", " + max + "]");
        }
        return value;
    }

    private static double decimal(JsonNode root, String path, double fallback,
                                  double min, double max) {
        JsonNode n = node(root, path);
        double value;
        if (n == null) {
            value = fallback;
        } else if (n.isNumber()) {
            value = n.asDouble();
        } else if (n.isString()) {
            try {
                value = Double.parseDouble(n.stringValue().trim());
            } catch (NumberFormatException ex) {
                throw new ConfigLoadException("配置项 " + path + " 必须是数字，实际为: " + n);
            }
        } else {
            throw new ConfigLoadException("配置项 " + path + " 必须是数字，实际为: " + n);
        }
        if (value < min || value > max) {
            throw new ConfigLoadException(
                    "配置项 " + path + "=" + value + " 超出允许范围 [" + min + ", " + max + "]");
        }
        return value;
    }

    private static boolean bool(JsonNode root, String path, boolean fallback) {
        JsonNode n = node(root, path);
        if (n == null) {
            return fallback;
        }
        if (n.isBoolean()) {
            return n.booleanValue();
        }
        if (n.isString() && ("true".equalsIgnoreCase(n.stringValue())
                || "false".equalsIgnoreCase(n.stringValue()))) {
            return Boolean.parseBoolean(n.stringValue());
        }
        throw new ConfigLoadException("配置项 " + path + " 必须是布尔，实际为: " + n);
    }

    private static String text(JsonNode root, String path, String fallback) {
        JsonNode n = node(root, path);
        if (n == null) {
            return fallback;
        }
        if (!n.isString()) {
            throw new ConfigLoadException("配置项 " + path + " 必须是字符串，实际为: " + n);
        }
        String v = n.stringValue();
        return (v == null || v.isBlank()) ? fallback : v;
    }

    // ------------------------------------------------------------ 哈希

    /** 给定快照的规范字段全集（configHash 的唯一依据，<b>覆盖全部可调生效值</b>）。 */
    private static Map<String, Object> hashSpecOf(Snapshot s) {
        EngineConfig c = s.engineConfig();
        Map<String, Object> spec = new TreeMap<>();

        spec.put("rulesetVersion", c.rulesetVersion());
        spec.put("r1_1.similarityThreshold", c.similarityThreshold());
        spec.put("r1_1.topN", s.r11TopN());
        spec.put("r2_1.commuteDeviationMin", c.commuteDeviationThreshold());
        spec.put("r3_1.detourThreshold", c.detourThreshold());
        spec.put("r4_1.coverageThreshold", c.coverageThreshold());
        spec.put("pace.easy", c.easyBudgetMinutes());
        spec.put("pace.standard", c.standardBudgetMinutes());
        spec.put("pace.compact", c.compactBudgetMinutes());
        spec.put("fallbackDurationMin", c.fallbackDurationMin());
        spec.put("bufferMin", c.defaultBufferMin());
        spec.put("maxItemsPerDay", c.maxItemsPerDay());
        spec.put("maxDays", c.maxDays());

        for (String code : ALL_SWITCHES) {
            spec.put("switch." + code, switchOfEngine(c, code));
        }

        spec.put("scheduling.defaultDayStart", s.defaultDayStart());
        spec.put("scheduling.transportMode", s.defaultTransportMode());
        spec.put("validation.maxRepairIterations", s.maxRepairIterations());
        spec.put("validation.idempotencyWindowSeconds", s.idempotencyWindowSeconds());
        spec.put("cache.l1TtlMinutes", s.l1TtlMinutes());
        spec.put("cache.l1MaxSize", s.l1MaxSize());
        spec.put("cache.negativeTtlMinutes", s.negativeTtlMinutes());
        spec.put("external.amap.timeoutSeconds", s.amapTimeoutSeconds());
        spec.put("external.amap.retryTotalAttempts", s.amapRetryTotalAttempts());
        spec.put("external.llm.timeoutSeconds", s.llmTimeoutSeconds());
        spec.put("external.llm.fallbackTemplate", s.llmFallbackTemplate());
        spec.put("report.scoreCapDay", s.scoreCapDay());
        spec.put("report.scoreCapTrip", s.scoreCapTrip());
        return spec;
    }

    private static boolean switchOfEngine(EngineConfig c, String code) {
        return switch (code) {
            case "R1.1" -> c.ruleR11Enabled();
            case "R1.2" -> c.ruleR12Enabled();
            case "R2.1" -> c.ruleR21Enabled();
            case "R2.2" -> c.ruleR22Enabled();
            case "R2.3", "R2.4" -> true;
            case "R3.1" -> c.ruleR31Enabled();
            case "R3.2" -> c.ruleR32Enabled();
            case "R4.1" -> c.ruleR41Enabled();
            case "R4.2" -> c.ruleR42Enabled();
            case "W1" -> c.ruleW1Enabled();
            default -> true;
        };
    }

    private String computeHashOf(Snapshot target) {
        try {
            String json = objectMapper.writeValueAsString(hashSpecOf(target));
            return sha256(json);
        } catch (JacksonException ex) {
            throw new ConfigLoadException("配置哈希计算失败", ex);
        }
    }

    static String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(bytes);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 not available", ex);
        }
    }

    // ------------------------------------------------------------ 内部类型

    /** 配置读取/校验失败。由控制层映射为 50001。 */
    public static class ConfigLoadException extends RuntimeException {
        public ConfigLoadException(String message) {
            super(message);
        }

        public ConfigLoadException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** 不可变配置快照。 */
    private record Snapshot(EngineConfig engineConfig,
                            String defaultDayStart,
                            String defaultTransportMode,
                            int maxRepairIterations,
                            int idempotencyWindowSeconds,
                            int l1TtlMinutes,
                            int l1MaxSize,
                            int negativeTtlMinutes,
                            int amapTimeoutSeconds,
                            int amapRetryTotalAttempts,
                            int llmTimeoutSeconds,
                            boolean llmFallbackTemplate,
                            int scoreCapDay,
                            int scoreCapTrip,
                            int r11TopN,
                            String source,
                            LocalDateTime loadedAt,
                            String configHash) {

        String rulesetVersion() {
            return engineConfig.rulesetVersion();
        }

        Snapshot withConfigHash(String hash) {
            return new Snapshot(engineConfig, defaultDayStart, defaultTransportMode,
                    maxRepairIterations, idempotencyWindowSeconds, l1TtlMinutes, l1MaxSize,
                    negativeTtlMinutes, amapTimeoutSeconds, amapRetryTotalAttempts,
                    llmTimeoutSeconds, llmFallbackTemplate, scoreCapDay, scoreCapTrip,
                    r11TopN, source, loadedAt, hash);
        }
    }
}