package com.journey.domain.enums;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 规则码契约值编解码：枚举常量名与对外契约值（{@code R1.1}）必须一一对应。
 */
class RuleCodeTest {

    private final JsonMapper mapper = JsonMapper.builder().build();

    @Test
    void serializesContractCodeWithDot() {
        assertThat(mapper.writeValueAsString(RuleCode.R2_3)).isEqualTo("\"R2.3\"");
    }

    @Test
    void deserializesContractCode() {
        assertThat(mapper.readValue("\"R4.1\"", RuleCode.class)).isEqualTo(RuleCode.R4_1);
    }
}
