package com.journey.application;

import com.journey.api.dto.FindingDto;
import com.journey.api.dto.ItemRefDto;
import com.journey.domain.enums.FindingLevel;
import com.journey.domain.enums.RuleCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.core.JacksonException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 2.4 阶段的占位编排器：<b>不实现任何校验规则</b>。
 *
 * <p>它的存在意义是让任务链端到端可跑通：读取输入快照里的 items，为每一项生成一条
 * {@code R2.3} 的 {@code UNKNOWN} 发现（原因码 {@code RULE_NOT_IMPLEMENTED}），
 * 既不产生 fail，也不扣分，符合「unknown 不扣分、不计 pass」的口径。
 *
 * <p><b>2.7 接入 A 的真实规则引擎后，本类应被替换</b>，届时
 * {@link ValidationOrchestrator} 的实现名会改为 {@code RuleSetOrchestrator} 之类。
 */
@Component
public class PlaceholderOrchestrator implements ValidationOrchestrator {

    private static final Logger log = LoggerFactory.getLogger(PlaceholderOrchestrator.class);

    static final String RULESET_VERSION = "1.0.0";
    static final String RULE_VERSION = "1.0.0";

    /**
     * 固定的配置哈希前缀。真实实现应按阈值/开关等内容计算；
     * 2.4 阶段用常量以便报告可读、可测。
     */
    static final String CONFIG_HASH = "0000000000000000000000000000000000000000000000000000000000000000";

    private final ObjectMapper objectMapper;

    public PlaceholderOrchestrator(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public String rulesetVersion() {
        return RULESET_VERSION;
    }

    @Override
    public String configHash() {
        return CONFIG_HASH;
    }

    /**
     * 每天产出一条日级发现（{@code itemRef.orderNo = 0}，规则 R2.4），
     * 再逐项产出一条项级发现（{@code orderNo = 1–10}，规则 R2.3），均为 UNKNOWN。
     *
     * <p>这样报告里同时存在日级与项级样本，前端可验证 {@code orderNo=0} 能正常挂到当天。
     *
     * <p>输入快照结构（由 {@code TripAppService#buildInputSnapshot} 生成）：
     * <pre>
     * {"tripId":1,"days":[{"dayNo":1,"date":"...","dayStartTime":"09:00",
     *                      "items":[{"orderNo":1,"itemId":10,"poiName":"陈家祠",...}]}]}
     * </pre>
     */
    @Override
    public List<FindingDto> validate(String snapshot) {
        List<FindingDto> findings = new ArrayList<>();
        if (snapshot == null || snapshot.isBlank()) {
            return findings;
        }
        try {
            JsonNode root = objectMapper.readTree(snapshot);
            JsonNode days = root.get("days");
            if (days == null || !days.isArray()) {
                return findings;
            }
            for (JsonNode day : days) {
                int dayNo = day.path("dayNo").asInt();

                // 每日一条日级发现，orderNo = 0（契约 v2.0.1）
                Map<String, Object> dayFacts = new LinkedHashMap<>();
                dayFacts.put("ruleCode", RuleCode.R2_4.getCode());
                dayFacts.put("reason", "RULE_NOT_IMPLEMENTED");
                dayFacts.put("note", "日级规则样本：orderNo=0 表示作用于该天整体");
                dayFacts.put("dayNo", dayNo);
                findings.add(new FindingDto(
                        new ItemRefDto(dayNo, 0),
                        RuleCode.R2_4,
                        RULE_VERSION,
                        FindingLevel.UNKNOWN,
                        dayFacts,
                        "日级规则引擎尚未接入，当天整体未判定",
                        0,
                        Boolean.FALSE,
                        null));

                JsonNode items = day.get("items");
                if (items == null || !items.isArray()) {
                    continue;
                }
                for (JsonNode item : items) {
                    int orderNo = item.path("orderNo").asInt();
                    String poiName = item.path("poiName").asString();

                    Map<String, Object> facts = new LinkedHashMap<>();
                    facts.put("ruleCode", RuleCode.R2_3.getCode());
                    facts.put("reason", "RULE_NOT_IMPLEMENTED");
                    facts.put("note", "阶段二 2.4 仅打通任务链，规则判定由 2.5/2.7 接入");
                    facts.put("poiName", poiName);

                    findings.add(new FindingDto(
                            new ItemRefDto(dayNo, orderNo),
                            RuleCode.R2_3,
                            RULE_VERSION,
                            FindingLevel.UNKNOWN,
                            facts,
                            "规则引擎尚未接入，本项未判定",
                            0,
                            Boolean.FALSE,
                            item.path("durationSource").asString("fallback_rule")));
                }
            }
        } catch (JacksonException ex) {
            log.warn("Unable to parse input snapshot for placeholder validation", ex);
        }
        log.info("Placeholder orchestration produced {} findings", findings.size());
        return findings;
    }
}