package com.journey.application;

import com.journey.domain.validation.engine.EngineConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;

/**
 * {@link ConfigService} 默认实现：参数取自 {@link EngineConfig#defaults()}，
 * 阶段三新增项走接口默认值。
 *
 * <p>哈希只依赖 {@link #hashSpec()} 的内容，因此同配置必然同哈希；
 * 改动任何可调参数都会改变 configHash，使幂等判定与可复现校验能感知变化。
 */
@Component
public class DefaultConfigService implements ConfigService {

    private static final Logger log = LoggerFactory.getLogger(DefaultConfigService.class);

    private final ObjectMapper objectMapper;
    private final EngineConfig effective;
    private final String configHash;

    /**
     * @param objectMapper 序列化用
     * @param ruleProperties 规则开关，来自 {@code rules.switches}（缺省全 true）
     */
    public DefaultConfigService(ObjectMapper objectMapper, RuleProperties ruleProperties) {
        this.objectMapper = objectMapper;
        Map<String, Boolean> switches = ruleProperties == null
                ? Map.of() : ruleProperties.getSwitches();
        this.effective = buildEffective(switches == null ? Map.of() : switches);
        this.configHash = computeHash();
        log.info("Rule config initialised: rulesetVersion={}, switches=[R1.1={}, R1.2={}, "
                        + "R2.1={}, R2.2={}], configHash={}",
                effective.rulesetVersion(),
                effective.ruleR11Enabled(), effective.ruleR12Enabled(),
                effective.ruleR21Enabled(), effective.ruleR22Enabled(),
                configHash);
    }

    /**
     * 由 {@link EngineConfig#defaults()} 派生生效配置，仅覆盖四个规则开关。
     *
     * <p><b>单一来源</b>：阈值与其他参数仍来自 {@code EngineConfig.defaults()}，
     * 这里只做开关的配置化覆盖，避免出现第二套参数表。
     * 缺省（配置项缺失或值为 null）按 {@code true} 处理。
     */
    static EngineConfig buildEffective(Map<String, Boolean> switches) {
        EngineConfig base = EngineConfig.defaults();
        return new EngineConfig(
                base.easyBudgetMinutes(),
                base.standardBudgetMinutes(),
                base.compactBudgetMinutes(),
                base.defaultBufferMin(),
                base.fallbackDurationMin(),
                base.detourThreshold(),
                base.coverageThreshold(),
                base.rulesetVersion(),
                base.ruleVersion(),
                base.similarityThreshold(),
                base.commuteDeviationThreshold(),
                switchOf(switches, "R1.1"),
                switchOf(switches, "R1.2"),
                switchOf(switches, "R2.1"),
                switchOf(switches, "R2.2"));
    }

    /** 读取开关；缺失或 null 一律按 true。 */
    static boolean switchOf(Map<String, Boolean> switches, String ruleCode) {
        Boolean value = switches.get(ruleCode);
        return value == null || value;
    }

    @Override
    public String rulesetVersion() {
        return effective.rulesetVersion();
    }

    @Override
    public String configHash() {
        return configHash;
    }

    @Override
    public EngineConfig effective() {
        return effective;
    }

    private String computeHash() {
        try {
            String json = objectMapper.writeValueAsString(hashSpec());
            return sha256(json);
        } catch (JacksonException ex) {
            throw new IllegalStateException("配置哈希计算失败", ex);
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
}