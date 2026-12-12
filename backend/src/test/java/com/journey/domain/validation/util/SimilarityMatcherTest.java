package com.journey.domain.validation.util;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * R1.1 相似度口径回归：用 B 的 3.2 归一化样本（data/name_normalization_samples.json）
 * 逐条比对 Jaro-Winkler 复算值，容差 0.001。
 */
class SimilarityMatcherTest {

    @Test
    void matchesAllB32NormalizationSamples() throws Exception {
        Path repoRoot = repoRoot();
        JsonNode root = JsonMapper.builder().build().readTree(
                Files.readString(repoRoot.resolve("data/name_normalization_samples.json"),
                        StandardCharsets.UTF_8));
        JsonNode cases = root.get("cases");
        assertThat(cases).as("name_normalization_samples.json 缺少 cases").isNotNull();

        List<String> mismatches = new ArrayList<>();
        for (JsonNode node : cases) {
            String caseId = node.path("caseId").asString("");
            String input = node.path("inputName").asString("");
            JsonNode candidate = node.get("candidate");
            String candidateName = candidate == null ? "" : candidate.path("name").asString("");
            double expected = node.path("similarity").asDouble(-1);
            double actual = SimilarityMatcher.similarity(input, candidateName);
            if (Math.abs(actual - expected) > 0.001) {
                mismatches.add(String.format("%s: JW('%s','%s') expected=%.3f actual=%.4f",
                        caseId, input, candidateName, expected, actual));
            }
        }
        assertThat(mismatches)
                .as("Jaro-Winkler 与 B 的样本不一致")
                .isEmpty();
    }

    @Test
    void emptyInputsAreZeroAndIdenticalInputsAreOne() {
        assertThat(SimilarityMatcher.similarity(null, "陈家祠")).isZero();
        assertThat(SimilarityMatcher.similarity("  ", "陈家祠")).isZero();
        assertThat(SimilarityMatcher.similarity("陈家祠", "陈家祠")).isEqualTo(1.0);
        assertThat(SimilarityMatcher.similarity("　广州 塔　", "广州塔")).isGreaterThan(0.9);
    }

    /** Maven 在 backend/ 下运行；IDE 可能在仓库根目录。 */
    private static Path repoRoot() {
        Path cwd = Path.of("").toAbsolutePath();
        if (Files.isDirectory(cwd.resolve("data"))) {
            return cwd;
        }
        Path parent = cwd.getParent();
        if (parent != null && Files.isDirectory(parent.resolve("data"))) {
            return parent;
        }
        throw new IllegalStateException("无法定位仓库根目录（缺少 data/）");
    }
}
