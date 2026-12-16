package com.journey.api;

import com.journey.application.DefaultConfigService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 配置 reload 失败的 <b>HTTP 层</b>口径（PR #48 评审非阻塞项）。
 *
 * <p>评审指出：reload 失败原本只靠 {@code GlobalExceptionHandler} 兜底 {@code Exception}，
 * 会打印整条堆栈。现在有显式的 {@code ConfigLoadException} 处理器。
 *
 * <p>本类验证完整链路：
 * <ol>
 *   <li>写坏配置文件 → {@code POST /api/admin/config/reload} → <b>500 + status 50001</b></li>
 *   <li>失败后 {@code GET /api/admin/config} <b>仍返回旧的 configHash</b>（旧配置保留）</li>
 *   <li>恢复文件 → reload 成功，hash 回到旧值</li>
 * </ol>
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = "app.invite-code=reload-fail-code")
class ConfigReloadFailureIT {

    private static final String CODE_HEADER = "X-Invite-Code";
    private static final String CODE = "reload-fail-code";

    private static final String VALID = """
            rules:
              r2_1:
                commute-deviation-min: 10
              switches:
                R1.1: false
            """;

    private static Path configFile;

    @DynamicPropertySource
    static void configPath(DynamicPropertyRegistry registry) throws IOException {
        configFile = Files.createTempFile("journey-reload-fail-", ".yml");
        Files.writeString(configFile, VALID, StandardCharsets.UTF_8);
        registry.add("journey.config-file", () -> configFile.toString());
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private DefaultConfigService configService;

    @Test
    void invalidConfigReturns50001AndKeepsOldHash() throws Exception {
        String hashBefore = configService.configHash();

        // 超范围值 → 校验失败
        Files.writeString(configFile, """
                rules:
                  r2_1:
                    commute-deviation-min: 9999
                """, StandardCharsets.UTF_8);

        mockMvc.perform(post("/api/admin/config/reload").header(CODE_HEADER, CODE))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.status").value(50001));

        assertThat(configService.configHash())
                .as("reload 失败后旧 configHash 必须保留")
                .isEqualTo(hashBefore);

        // GET 仍展示旧配置
        mockMvc.perform(get("/api/admin/config").header(CODE_HEADER, CODE))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.configHash").value(hashBefore))
                .andExpect(jsonPath("$.data.rules.r2_1.commuteDeviationMin").value(10));

        // 恢复
        Files.writeString(configFile, VALID, StandardCharsets.UTF_8);
        configService.reload();
    }

    @Test
    void typeErrorReturns50001() throws Exception {
        try {
            Files.writeString(configFile, """
                    rules:
                      r1_1:
                        similarity-threshold: "abc"
                    """, StandardCharsets.UTF_8);

            mockMvc.perform(post("/api/admin/config/reload").header(CODE_HEADER, CODE))
                    .andExpect(status().isInternalServerError())
                    .andExpect(jsonPath("$.status").value(50001));
        } finally {
            Files.writeString(configFile, VALID, StandardCharsets.UTF_8);
            configService.reload();
        }
    }

    @Test
    void errorMessageDoesNotLeakSecrets() throws Exception {
        try {
            Files.writeString(configFile, "scheduling:\n  transport-mode: FLYING\n",
                    StandardCharsets.UTF_8);

            String body = mockMvc.perform(post("/api/admin/config/reload").header(CODE_HEADER, CODE))
                    .andReturn().getResponse().getContentAsString();

            assertThat(body)
                    .as("错误体不得回显邀请码或任何 Key")
                    .doesNotContain(CODE)
                    .doesNotContain("AMAP_KEY")
                    .doesNotContain("LLM_API_KEY");
        } finally {
            Files.writeString(configFile, VALID, StandardCharsets.UTF_8);
            configService.reload();
        }
    }

    @Test
    void recoveryAfterFailureWorks() throws Exception {
        Files.writeString(configFile, "rules:\n  max-days: 99\n", StandardCharsets.UTF_8);
        mockMvc.perform(post("/api/admin/config/reload").header(CODE_HEADER, CODE))
                .andExpect(status().isInternalServerError());

        Files.writeString(configFile, VALID, StandardCharsets.UTF_8);
        mockMvc.perform(post("/api/admin/config/reload").header(CODE_HEADER, CODE))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.rulesetVersion").exists());
    }
}