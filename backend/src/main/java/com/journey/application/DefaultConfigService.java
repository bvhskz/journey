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

    public DefaultConfigService(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
        this.effective = EngineConfig.defaults();
        this.configHash = computeHash();
        log.info("Rule config initialised: rulesetVersion={}, configHash={}",
                effective.rulesetVersion(), configHash);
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