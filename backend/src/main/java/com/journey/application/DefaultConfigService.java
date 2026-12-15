package com.journey.application;

import com.journey.domain.validation.engine.EngineConfig;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.JsonNode;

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
import java.util.Map;
import java.util.TreeMap;

/**
 * {@link ConfigService} 默认实现：<b>七组配置全外置 + 热重载</b>（阶段五 5.3）。
 *
 * <h2>配置源（优先级从高到低）</h2>
 * <ol>
 *   <li>环境变量 {@code JOURNEY_CONFIG_FILE} 指向的 YAML 文件</li>
 *   <li>工作目录下的 {@code config/journey.yml}</li>
 *   <li>{@code classpath:/journey-default.yml}（随包发布的出厂默认）</li>
 *   <li>代码内 {@link EngineConfig#defaults()}（最终兜底，保证永不缺值）</li>
 * </ol>
 *
 * <p><b>不含任何密钥</b>：高德 Key / 大模型 Key / 邀请码只走环境变量，
 * 本类的配置响应只暴露 `configured` 布尔。
 *
 * <h2>热重载语义</h2>
 * <ul>
 *   <li>{@link #reload()} 重新读取配置源 → 校验 → <b>原子切换</b>；</li>
 *   <li>读取或校验失败<b>保留旧配置与旧 configHash</b>，异常向上抛（端点映射 50001）；</li>
 *   <li>生效时机：<b>下一次 validate / repair 开始时</b>；已开始的任务用开始时的 {@link EngineConfig}
 *       快照（方法参数传入），不会中途换配置；</li>
 *   <li>历史报告读各自 run 的 {@code report_snapshot}，不受 reload 影响。</li>
 * </ul>
 *
 * <p>线程安全：{@code volatile} 引用整体替换，读侧无锁。
 */
@Component
public class DefaultConfigService implements ConfigService {

    private static final Logger log = LoggerFactory.getLogger(DefaultConfigService.class);

    /** 出厂默认配置文件（随 jar 发布）。 */
    private static final String DEFAULTS_LOCATION = "/journey-default.yml";
    /** 工作目录下的可选覆盖文件。 */
    private static final String LOCAL_FILE = "config/journey.yml";

    private final ObjectMapper objectMapper;
    private final RuleProperties ruleProperties;
    private final String configFileOverride;

    /** 当前生效快照。整体替换，读侧无锁。 */
    private volatile Snapshot snapshot;

    /**
     * @param objectMapper       序列化用
     * @param ruleProperties     {@code rules.switches} 兜底（YAML 没写开关时用）
     * @param configFileOverride {@code JOURNEY_CONFIG_FILE} 环境变量（可空）
     */
    @org.springframework.beans.factory.annotation.Autowired
    public DefaultConfigService(ObjectMapper objectMapper,
                                RuleProperties ruleProperties,
                                @Value("${journey.config-file:}") String configFileOverride) {
        this.objectMapper = objectMapper;
        this.ruleProperties = ruleProperties;
        this.configFileOverride = configFileOverride;
    }

    /**
     * 测试用兼容构造：不带 {@code JOURNEY_CONFIG_FILE} 覆盖。
     *
     * <p>既有单测（如 {@code ConfigServiceSwitchTest}）用这个两参形式构造，
     * 保持向后兼容；生产走 Spring 的三参构造。
     */
    public DefaultConfigService(ObjectMapper objectMapper, RuleProperties ruleProperties) {
        this(objectMapper, ruleProperties, "");
        // 手动构造（单测）不走 Spring 的 @PostConstruct，这里直接初始化，
        // 避免测试拿到未加载的 null 快照。Spring 路径下 init() 会再跑一次，幂等无害。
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
        Snapshot fresh = load();   // 读取 + 校验；失败直接抛，旧快照不动
        Snapshot old = this.snapshot;
        this.snapshot = fresh;     // 原子切换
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

    /** 全部可调生效值（含非 EngineConfig 的部分），用于 configHash 与 admin 响应。 */
    @Override
    public Map<String, Object> hashSpec() {
        return hashSpecOf(snapshot);
    }

    /** 给定快照的规范字段全集（configHash 的唯一依据）。 */
    private static Map<String, Object> hashSpecOf(Snapshot s) {
        Map<String, Object> spec = new TreeMap<>();
        EngineConfig c = s.engineConfig();

        // ---- rules ----
        spec.put("rulesetVersion", c.rulesetVersion());
        spec.put("r1_1.similarityThreshold", c.similarityThreshold());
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
        spec.put("switch.R1.1", c.ruleR11Enabled());
        spec.put("switch.R1.2", c.ruleR12Enabled());
        spec.put("switch.R2.1", c.ruleR21Enabled());
        spec.put("switch.R2.2", c.ruleR22Enabled());
        spec.put("switch.R3.1", c.ruleR31Enabled());
        spec.put("switch.R3.2", c.ruleR32Enabled());
        spec.put("switch.R4.1", c.ruleR41Enabled());
        spec.put("switch.R4.2", c.ruleR42Enabled());
        spec.put("switch.W1", c.ruleW1Enabled());

        // ---- scheduling ----
        spec.put("scheduling.defaultDayStart", s.defaultDayStart());
        spec.put("scheduling.transportMode", s.defaultTransportMode());

        // ---- validation ----
        spec.put("validation.maxRepairIterations", s.maxRepairIterations());
        spec.put("validation.idempotencyWindowSeconds", s.idempotencyWindowSeconds());

        // ---- cache ----
        spec.put("cache.l1TtlMinutes", s.l1TtlMinutes());
        spec.put("cache.l1MaxSize", s.l1MaxSize());
        spec.put("cache.negativeTtlMinutes", s.negativeTtlMinutes());

        // ---- external（只放参数，不放 Key）----
        spec.put("external.amap.timeoutSeconds", s.amapTimeoutSeconds());
        spec.put("external.amap.retry", s.amapRetry());
        spec.put("external.llm.timeoutSeconds", s.llmTimeoutSeconds());
        spec.put("external.llm.fallbackTemplate", s.llmFallbackTemplate());

        // ---- report ----
        spec.put("report.scoreCapDay", s.scoreCapDay());
        spec.put("report.scoreCapTrip", s.scoreCapTrip());

        // ---- app（邀请码/Key 只放布尔，不参与哈希——它们不是可调参数）----
        return spec;
    }

    // ------------------------------------------------------------ 加载与校验

    /** 一次性读取并校验，产出一个不可变快照。 */
    private Snapshot load() {
        JsonNode root = readConfigNode();
        EngineConfig engineConfig = buildEngineConfig(root);
        Snapshot snapshotWithoutHash = new Snapshot(
                engineConfig,
                text(root, "scheduling.default-day-start", "09:00"),
                text(root, "scheduling.transport-mode", "TRANSIT"),
                integer(root, "validation.max-repair-iterations", 3, 1, 20),
                integer(root, "validation.idempotency-window-seconds", 10, 1, 3600),
                integer(root, "cache.l1-ttl-minutes", 10, 1, 1440),
                integer(root, "cache.l1-max-size", 1000, 1, 100000),
                integer(root, "cache.negative-ttl-minutes", 2, 0, 1440),
                integer(root, "external.amap.timeout-seconds", 5, 1, 60),
                integer(root, "external.amap.retry", 3, 0, 10),
                integer(root, "external.llm.timeout-seconds", 30, 1, 300),
                bool(root, "external.llm.fallback-template", true),
                integer(root, "report.score-cap-day", 2, 1, 100),
                integer(root, "report.score-cap-trip", 1, 1, 100),
                sourceDescription(),
                LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS),
                // 占位，下面立即用真实哈希替换（哈希依赖上面的全部字段）
                "");
        // configHash 必须覆盖【全部】可调生效值：先构出不含 hash 的快照，
        // 用它的 hashSpec 计算 SHA-256，再产出自带 hash 的最终快照。
        String hash = computeHashOf(snapshotWithoutHash);
        return new Snapshot(
                snapshotWithoutHash.engineConfig(),
                snapshotWithoutHash.defaultDayStart(),
                snapshotWithoutHash.defaultTransportMode(),
                snapshotWithoutHash.maxRepairIterations(),
                snapshotWithoutHash.idempotencyWindowSeconds(),
                snapshotWithoutHash.l1TtlMinutes(),
                snapshotWithoutHash.l1MaxSize(),
                snapshotWithoutHash.negativeTtlMinutes(),
                snapshotWithoutHash.amapTimeoutSeconds(),
                snapshotWithoutHash.amapRetry(),
                snapshotWithoutHash.llmTimeoutSeconds(),
                snapshotWithoutHash.llmFallbackTemplate(),
                snapshotWithoutHash.scoreCapDay(),
                snapshotWithoutHash.scoreCapTrip(),
                snapshotWithoutHash.source(),
                snapshotWithoutHash.loadedAt(),
                hash);
    }

    /** 用给定快照的 hashSpec 计算 SHA-256（不依赖 this.snapshot，避免递归）。 */
    private String computeHashOf(Snapshot target) {
        try {
            String json = objectMapper.writeValueAsString(hashSpecOf(target));
            return sha256(json);
        } catch (JacksonException ex) {
            throw new ConfigLoadException("配置哈希计算失败", ex);
        }
    }

    /**
     * 由配置树构建 {@link EngineConfig}。
     *
     * <p>缺省值 = {@link EngineConfig#defaults()}，即<b>不写 YAML 行为完全不变</b>。
     */
    EngineConfig buildEngineConfig(JsonNode root) {
        EngineConfig d = EngineConfig.defaults();
        Map<String, Boolean> yamlSwitches = switchesFrom(root);

        String rulesetVersion = text(root, "rules.ruleset-version", d.rulesetVersion());
        if (rulesetVersion == null || rulesetVersion.isBlank()) {
            rulesetVersion = d.rulesetVersion();
        }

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
                switchValue(yamlSwitches, "R1.1", d.ruleR11Enabled()),
                switchValue(yamlSwitches, "R1.2", d.ruleR12Enabled()),
                switchValue(yamlSwitches, "R2.1", d.ruleR21Enabled()),
                switchValue(yamlSwitches, "R2.2", d.ruleR22Enabled()),
                switchValue(yamlSwitches, "R3.1", d.ruleR31Enabled()),
                switchValue(yamlSwitches, "R3.2", d.ruleR32Enabled()),
                switchValue(yamlSwitches, "R4.1", d.ruleR41Enabled()),
                switchValue(yamlSwitches, "R4.2", d.ruleR42Enabled()),
                switchValue(yamlSwitches, "W1", d.ruleW1Enabled()),
                integer(root, "rules.max-items-per-day", d.maxItemsPerDay(), 1, 50),
                integer(root, "rules.max-days", d.maxDays(), 1, 30),
                text(root, "scheduling.default-day-start", d.defaultDayStart()));
    }

    /**
     * 读取规则开关。
     *
     * <p>优先级：YAML {@code rules.switches} > Spring {@code rules.switches}（RuleProperties）> 默认。
     * 未在任一来源出现的开关按默认值处理（W1 默认 false，其余 true）。
     */
    Map<String, Boolean> switchesFrom(JsonNode root) {
        Map<String, Boolean> result = new LinkedHashMap<>();
        // 先铺 Spring 配置里的（兼容阶段三 3.4 的 rules.switches）
        if (ruleProperties != null && ruleProperties.getSwitches() != null) {
            result.putAll(ruleProperties.getSwitches());
        }
        // YAML 覆盖
        JsonNode node = root == null ? null : root.path("rules").path("switches");
        if (node != null && node.isObject()) {
            node.propertyNames().forEach(name -> {
                JsonNode v = node.path(name);
                if (v.isBoolean()) {
                    result.put(name, v.booleanValue());
                }
            });
        }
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
     * <p>找不到外部文件时回落到 classpath 默认；两者都没有则返回空对象（全部走代码默认）。
     * <b>读到了但解析失败会抛异常</b>——那是配置错误，必须让 reload 失败而不是静默用默认。
     */
    private JsonNode readConfigNode() {
        Path external = resolveExternalPath();
        if (external != null && Files.isReadable(external)) {
            try {
                return yamlToTree(external.toString());
            } catch (IOException | JacksonException ex) {
                throw new ConfigLoadException("读取配置源失败: " + external, ex);
            }
        }
        // classpath 里的出厂默认
        try {
            org.springframework.core.io.ClassPathResource res =
                    new org.springframework.core.io.ClassPathResource(
                            "journey-default.yml");
            if (!res.exists()) {
                return objectMapper.readTree("{}");
            }
            return yamlToTree("classpath:journey-default.yml");
        } catch (IOException | JacksonException ex) {
            throw new ConfigLoadException("读取出厂默认配置失败", ex);
        }
    }

    /**
     * YAML → JSON 树。
     *
     * <p>Jackson 3 的 {@code ObjectMapper} 默认只认 JSON，读 YAML 需要额外的
     * {@code YAMLFactory}。这里改用 Spring 自带的 {@link YamlPropertySourceLoader}
     * 解析成扁平的属性表（{@code rules.r1_1.similarity-threshold=0.6}），
     * 再按点号重建树——这样也自然支持 {@code a.b.c} 形式的嵌套取值。
     *
     * <p>属性值保持原始字符串（Spring 的 YAML 源统一转成 String），
     * 取值助手 {@link #integer}/{@link #decimal}/{@link #bool} 会做类型转换与范围校验。
     */
    private JsonNode yamlToTree(String location) throws IOException {
        org.springframework.core.io.Resource resource =
                location.startsWith("classpath:")
                        ? new org.springframework.core.io.ClassPathResource(
                                location.substring("classpath:".length()))
                        : new org.springframework.core.io.FileSystemResource(location);

        org.springframework.boot.env.YamlPropertySourceLoader loader =
                new org.springframework.boot.env.YamlPropertySourceLoader();
        java.util.List<org.springframework.core.env.PropertySource<?>> sources =
                loader.load("journey-config", resource);

        java.util.Map<String, Object> flat = new java.util.LinkedHashMap<>();
        for (org.springframework.core.env.PropertySource<?> ps : sources) {
            if (ps instanceof org.springframework.core.env.EnumerablePropertySource<?> eps) {
                for (String name : eps.getPropertyNames()) {
                    flat.put(name, eps.getProperty(name));
                }
            }
        }
        return flattenToTree(flat);
    }

    /** 把 {@code a.b.c=value} 的扁平属性表还原成嵌套 JSON 树。 */
    private JsonNode flattenToTree(java.util.Map<String, Object> flat) {
        tools.jackson.databind.node.ObjectNode root = objectMapper.createObjectNode();
        for (java.util.Map.Entry<String, Object> e : flat.entrySet()) {
            String[] segs = e.getKey().split("\\.");
            tools.jackson.databind.node.ObjectNode cur = root;
            for (int i = 0; i < segs.length - 1; i++) {
                JsonNode child = cur.path(segs[i]);
                if (child instanceof tools.jackson.databind.node.ObjectNode existing) {
                    cur = existing;
                } else {
                    tools.jackson.databind.node.ObjectNode created =
                            objectMapper.createObjectNode();
                    cur.set(segs[i], created);
                    cur = created;
                }
            }
            cur.set(segs[segs.length - 1], toJsonNode(e.getValue()));
        }
        return root;
    }

    /** 属性值 → JSON 节点：能解析成数字/布尔的就用对应类型，否则当字符串。 */
    private JsonNode toJsonNode(Object value) {
        if (value == null) {
            return tools.jackson.databind.node.NullNode.instance;
        }
        if (value instanceof Boolean b) {
            return tools.jackson.databind.node.BooleanNode.valueOf(b);
        }
        if (value instanceof Integer || value instanceof Long) {
            return tools.jackson.databind.node.LongNode.valueOf(((Number) value).longValue());
        }
        if (value instanceof Number n) {
            return tools.jackson.databind.node.DoubleNode.valueOf(n.doubleValue());
        }
        String s = String.valueOf(value).trim();
        if ("true".equalsIgnoreCase(s) || "false".equalsIgnoreCase(s)) {
            return tools.jackson.databind.node.BooleanNode.valueOf(Boolean.parseBoolean(s));
        }
        try {
            if (s.contains(".")) {
                return tools.jackson.databind.node.DoubleNode.valueOf(Double.parseDouble(s));
            }
            return tools.jackson.databind.node.LongNode.valueOf(Long.parseLong(s));
        } catch (NumberFormatException ignored) {
            return tools.jackson.databind.node.StringNode.valueOf(s);
        }
    }

    /** 解析外部配置路径：环境变量优先，其次工作目录。 */
    private Path resolveExternalPath() {
        if (configFileOverride != null && !configFileOverride.isBlank()) {
            return Paths.get(configFileOverride.trim()).toAbsolutePath();
        }
        Path local = Paths.get(LOCAL_FILE).toAbsolutePath();
        return Files.isReadable(local) ? local : null;
    }

    private String sourceDescription() {
        Path external = resolveExternalPath();
        if (external != null && Files.isReadable(external)) {
            return external.toString();
        }
        return "classpath:" + DEFAULTS_LOCATION;
    }

    // ------------------------------------------------------------ 取值助手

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

    private static int integer(JsonNode root, String path, int fallback, int min, int max) {
        JsonNode n = node(root, path);
        int value = (n != null && n.isNumber()) ? n.intValue() : fallback;
        if (value < min || value > max) {
            throw new ConfigLoadException(
                    "配置项 " + path + "=" + value + " 超出允许范围 [" + min + ", " + max + "]");
        }
        return value;
    }

    private static double decimal(JsonNode root, String path, double fallback,
                                  double min, double max) {
        JsonNode n = node(root, path);
        double value = (n != null && n.isNumber()) ? n.doubleValue() : fallback;
        if (value < min || value > max) {
            throw new ConfigLoadException(
                    "配置项 " + path + "=" + value + " 超出允许范围 [" + min + ", " + max + "]");
        }
        return value;
    }

    private static boolean bool(JsonNode root, String path, boolean fallback) {
        JsonNode n = node(root, path);
        return (n != null && n.isBoolean()) ? n.booleanValue() : fallback;
    }

    private static String text(JsonNode root, String path, String fallback) {
        JsonNode n = node(root, path);
        if (n == null || !n.isString()) {
            return fallback;
        }
        String v = n.stringValue();
        return (v == null || v.isBlank()) ? fallback : v;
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

    /** 配置读取/校验失败。由 AdminController 映射为 50001。 */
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
                            int amapRetry,
                            int llmTimeoutSeconds,
                            boolean llmFallbackTemplate,
                            int scoreCapDay,
                            int scoreCapTrip,
                            String source,
                            LocalDateTime loadedAt,
                            String configHash) {

        String rulesetVersion() {
            return engineConfig.rulesetVersion();
        }
    }
}