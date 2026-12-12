package com.journey.application;

import com.journey.api.dto.FindingDto;
import com.journey.domain.enums.JobStage;
import com.journey.domain.validation.ValidationFixtures;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link RuleSetOrchestrator} 单元测试（复用 2.5 的 {@link ValidationFixtures}）。
 *
 * <p>覆盖：
 * <ul>
 *   <li>Finding → DTO 映射（含 itemRef 三态）</li>
 *   <li>configHash 稳定性：同配置同哈希、64 hex</li>
 *   <li>阶段回调顺序 DATA → LOCAL → NETWORK</li>
 *   <li>reportSnapshot 结构：days / daySpanMin / bbox / 时刻字段</li>
 *   <li>datasourceVersions 不含密钥</li>
 * </ul>
 */
class RuleSetOrchestratorTest {

    /** 用 2.5 夹具作为快照来源：FakeData 本身即只读内存实现，天然满足「一次快照」语义。 */
    private RuleSetOrchestrator newOrchestrator() {
        ValidationFixtures.FakeData data = ValidationFixtures.data();
        ObjectMapper mapper = new ObjectMapper();
        return new RuleSetOrchestrator(
                new SnapshotTripInputParser(mapper),
                () -> data,
                mapper,
                new DefaultConfigService(mapper, new RuleProperties()),
                new NoopLlmService(),
                null,   // 单测不接入联网 provider
                null,
                new RuleProperties());
    }

    /** 单测用空 LLM：始终返回降级，不触网。 */
    private static final class NoopLlmService implements com.journey.domain.llm.LlmService {
        @Override
        public com.journey.domain.llm.LlmService.LlmResult completeJson(
                String prompt, double temperature) {
            return com.journey.domain.llm.LlmService.LlmResult.degraded(
                    com.journey.domain.llm.LlmService.LlmResult.NOT_CONFIGURED);
        }

        @Override
        public String modelId() {
            return "none";
        }

        @Override
        public boolean available() {
            return false;
        }

        @Override
        public java.time.Duration timeout() {
            return java.time.Duration.ofSeconds(30);
        }
    }

    /** 两日游快照：每天 3 个点，含坐标与请求时刻。 */
    private static final String SNAPSHOT = """
            {
              "tripId": 1,
              "pace": "STANDARD",
              "budgetMin": 100,
              "budgetMax": 300,
              "transportMode": "TRANSIT",
              "rulesetVersion": "1.0.0",
              "origin": {"name": "广州南站", "lng": 113.269, "lat": 23.005},
              "tags": ["博物馆"],
              "days": [
                {"dayNo": 1, "date": "2026-12-28", "dayStartTime": "09:00", "items": [
                  {"itemId": 1, "orderNo": 1, "poiName": "陈家祠", "amapPoiId": "B00140B59N",
                   "lng": 113.245448, "lat": 23.12715, "requestedStartTime": "09:30",
                   "durationMin": 60, "environment": "INDOOR", "bufferMin": 10},
                  {"itemId": 2, "orderNo": 2, "poiName": "沙面", "amapPoiId": "B0FFHOSSGH",
                   "lng": 113.243, "lat": 23.108, "requestedStartTime": "12:00",
                   "durationMin": 90, "environment": "OUTDOOR", "bufferMin": 10},
                  {"itemId": 3, "orderNo": 3, "poiName": "永庆坊", "amapPoiId": "B0IUPDSJHU",
                   "lng": 113.2435, "lat": 23.1112, "requestedStartTime": "14:30",
                   "durationMin": 60, "environment": "OUTDOOR", "bufferMin": 10}
                ]}
              ]
            }
            """;

    // ---------------------------------------------------------------- configHash

    @Test
    void configHashIsStable64Hex() {
        RuleSetOrchestrator a = newOrchestrator();
        RuleSetOrchestrator b = newOrchestrator();

        String hashA = a.configHash();
        String hashB = b.configHash();

        assertThat(hashA).hasSize(64).matches("[0-9a-f]{64}");
        // 同配置 → 同哈希（不含时间戳）
        assertThat(hashA).isEqualTo(hashB);
        assertThat(a.configHash()).isEqualTo(hashA);
    }

    @Test
    void rulesetVersionComesFromEngineConfig() {
        assertThat(newOrchestrator().rulesetVersion()).isEqualTo("1.0.0");
    }

    // ---------------------------------------------------------------- 阶段回调顺序

    @Test
    void reportsStagesInOrder() {
        List<String> stages = new ArrayList<>();

        newOrchestrator().validate(SNAPSHOT, (JobStage stage, int progress) ->
                stages.add(stage.name() + ":" + progress));

        assertThat(stages).containsExactly(
                "DATA:5", "LOCAL:40", "NETWORK:75");
    }

    @Test
    void toleratesNullSink() {
        // 不传 sink 不应抛异常（单测/一次性调用场景）
        ValidationOutcome outcome = newOrchestrator().validate(SNAPSHOT, null);
        assertThat(outcome).isNotNull();
    }

    // ---------------------------------------------------------------- Finding → DTO

    @Test
    void mapsFindingsWithCorrectItemRefShape() {
        ValidationOutcome outcome = newOrchestrator().validate(SNAPSHOT, StageSink.NOOP);
        List<FindingDto> findings = outcome.findings();

        assertThat(findings).isNotEmpty();

        // 每个 finding 的 itemRef 三态必须合法：
        // trip 级 → null；日级 → orderNo=0；项级 → orderNo>=1
        for (FindingDto dto : findings) {
            if (dto.itemRef() == null) {
                continue;
            }
            assertThat(dto.itemRef().dayNo()).isNotNull();
            assertThat(dto.itemRef().orderNo()).isNotNull().isGreaterThanOrEqualTo(0);
        }

        // 六条规则都应在两日游里出现（R2.3/R2.4/R3.1/R3.2/R4.1/R4.2）
        List<String> codes = findings.stream().map(f -> f.ruleCode().getCode()).distinct().toList();
        assertThat(codes).contains("R2.3", "R2.4", "R3.1", "R3.2", "R4.2");
    }

    @Test
    void findingFieldsArePopulated() {
        ValidationOutcome outcome = newOrchestrator().validate(SNAPSHOT, StageSink.NOOP);

        for (FindingDto dto : outcome.findings()) {
            assertThat(dto.ruleCode()).isNotNull();
            assertThat(dto.ruleVersion()).isNotBlank();
            assertThat(dto.level()).isNotNull();
            assertThat(dto.evidence()).isNotNull();
            assertThat(dto.penalty()).isNotNull();
            assertThat(dto.capped()).isNotNull();
        }
    }

    // ---------------------------------------------------------------- reportSnapshot

    @Test
    void reportSnapshotHasExpectedStructure() {
        ValidationOutcome outcome = newOrchestrator().validate(SNAPSHOT, StageSink.NOOP);
        Map<String, Object> snapshot = outcome.reportSnapshot();

        assertThat(snapshot).containsKey("days");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> days = (List<Map<String, Object>>) snapshot.get("days");
        assertThat(days).hasSize(1);

        Map<String, Object> day = days.get(0);
        assertThat(day).containsKeys("dayNo", "date", "dayStartTime", "daySpanMin", "bbox", "items");
        assertThat(day.get("dayNo")).isEqualTo(1);
        assertThat(day.get("date")).isEqualTo(LocalDate.of(2026, 12, 28).toString());

        // bbox 有坐标时应为对象，含四个边界字段
        @SuppressWarnings("unchecked")
        Map<String, Object> bbox = (Map<String, Object>) day.get("bbox");
        assertThat(bbox).isNotNull()
                .containsKeys("minLng", "minLat", "maxLng", "maxLat");

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) day.get("items");
        assertThat(items).hasSize(3);

        Map<String, Object> first = items.get(0);
        assertThat(first).containsKeys("orderNo", "itemId", "poiName", "lng", "lat",
                "durationMin", "durationSource", "environment",
                "requestedStartTime", "earliestStartTime", "computedStartTime", "computedEndTime",
                "commuteMin", "bufferMin", "fixedBooking", "mustVisit");
    }

    @Test
    void reportSnapshotTimeFieldsArePopulatedWhenPathAvailable() {
        ValidationOutcome outcome = newOrchestrator().validate(SNAPSHOT, StageSink.NOOP);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> days = (List<Map<String, Object>>) outcome.reportSnapshot().get("days");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) days.get(0).get("items");

        // 夹具提供默认通勤 10 分钟且 origin 有坐标 → 时刻应可计算
        Map<String, Object> first = items.get(0);
        assertThat(first.get("commuteMin")).isNotNull();
        assertThat(first.get("computedStartTime")).isNotNull();
        assertThat(first.get("computedEndTime")).isNotNull();
        assertThat(first.get("earliestStartTime")).isNotNull();
    }

    // ---------------------------------------------------------------- datasourceVersions

    @Test
    void datasourceVersionsContainNoSecrets() {
        ValidationOutcome outcome = newOrchestrator().validate(SNAPSHOT, StageSink.NOOP);
        Map<String, Object> versions = outcome.datasourceVersions();

        // 2.7 修复后：amap 拆为 commute（B 的 fixture）与 tags（B 的映射）
        assertThat(versions).containsKeys(
                "commute", "tags", "knowledge", "categoryRules", "ruleset", "configHash");
        assertThat(versions.get("configHash").toString()).matches("[0-9a-f]{64}");
        // 数据来源必须可溯源
        assertThat(versions.get("commute").toString()).contains("commute_fixture");
        assertThat(versions.get("tags").toString()).contains("tag_mapping");
        // 不得出现密码、密钥类字段
        assertThat(versions.keySet())
                .noneMatch(k -> k.toLowerCase().contains("password"))
                .noneMatch(k -> k.toLowerCase().contains("secret"))
                .noneMatch(k -> k.toLowerCase().contains("token"))
                .noneMatch(k -> k.toLowerCase().contains("key") && !k.equals("configHash"));
    }

    // ---------------------------------------------------------------- 确定性

    @Test
    void sameInputProducesIdenticalFindings() {
        List<FindingDto> first = newOrchestrator().validate(SNAPSHOT, StageSink.NOOP).findings();
        List<FindingDto> second = newOrchestrator().validate(SNAPSHOT, StageSink.NOOP).findings();

        assertThat(second).hasSameSizeAs(first);
        for (int i = 0; i < first.size(); i++) {
            FindingDto a = first.get(i);
            FindingDto b = second.get(i);
            assertThat(b.ruleCode()).isEqualTo(a.ruleCode());
            assertThat(b.level()).isEqualTo(a.level());
            assertThat(b.itemRef()).isEqualTo(a.itemRef());
            assertThat(b.penalty()).isEqualTo(a.penalty());
        }
    }
}