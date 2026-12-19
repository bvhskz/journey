package com.journey.application;

import com.journey.api.dto.CandidateItemDto;
import com.journey.api.dto.GenerateReq;
import com.journey.api.dto.GenerateRespDto;
import com.journey.api.dto.PreferencesOverrideDto;
import com.journey.api.dto.PreferencesParseResultDto;
import com.journey.api.dto.TripDto;
import com.journey.api.error.BizException;
import com.journey.api.error.ErrorCode;
import com.journey.domain.llm.LlmService;
import com.journey.domain.validation.engine.EngineConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

/**
 * 生成链路单元测试（三端点的 Service 层），<b>全部用 fake LLM，不联网</b>。
 *
 * <p>覆盖任务书 §7 要求：
 * <ul>
 *   <li>parse：200 正常、degraded、非法枚举/范围被过滤</li>
 *   <li>generate：越权字段被丢弃、每天 ≤10、degraded 模板</li>
 *   <li>import：合法文本、行号文案、requestedStartTime 保留</li>
 * </ul>
 */
class GenerationServiceTest {

    private final ObjectMapper mapper = new ObjectMapper();

    // ---------------------------------------------------------------- 偏好解析

    @Test
    void parseReturnsStructuredPreferences() {
        FakeLlm llm = FakeLlm.returning("""
                {"pace":"EASY","budgetMin":150,"budgetMax":250,"tags":["博物馆","园林"]}
                """);
        PreferenceParseService service = new PreferenceParseService(llm, mockTrips(2, "广州", "STANDARD"), mapper);

        PreferencesParseResultDto result = service.parse(1L, "轻松点，喜欢博物馆和园林，人均200左右");

        assertThat(result.degraded()).isFalse();
        assertThat(result.pace()).isEqualTo("EASY");
        assertThat(result.budgetMin()).isEqualTo(150);
        assertThat(result.budgetMax()).isEqualTo(250);
        assertThat(result.tags()).containsExactly("博物馆", "园林");
    }

    @Test
    void parseDegradesWhenLlmNotConfigured() {
        FakeLlm llm = FakeLlm.notConfigured();
        PreferenceParseService service = new PreferenceParseService(llm, mockTrips(2, "广州", "STANDARD"), mapper);

        PreferencesParseResultDto result = service.parse(1L, "随便");

        assertThat(result.degraded()).isTrue();
        assertThat(result.pace()).isNull();
        assertThat(result.tags()).isEmpty();
    }

    @Test
    void parseDegradesWhenOutputNotJson() {
        FakeLlm llm = FakeLlm.returning("这不是 JSON");
        PreferenceParseService service = new PreferenceParseService(llm, mockTrips(2, "广州", "STANDARD"), mapper);

        assertThat(service.parse(1L, "随便").degraded()).isTrue();
    }

    @Test
    void parseFiltersIllegalPace() {
        FakeLlm llm = FakeLlm.returning("""
                {"pace":"INSANE","budgetMin":100,"budgetMax":200,"tags":[]}
                """);
        PreferenceParseService service = new PreferenceParseService(llm, mockTrips(2, "广州", "STANDARD"), mapper);

        PreferencesParseResultDto result = service.parse(1L, "x");

        // 非法枚举被过滤为 null，但不算 degraded
        assertThat(result.degraded()).isFalse();
        assertThat(result.pace()).isNull();
        assertThat(result.budgetMin()).isEqualTo(100);
    }

    @Test
    void parseFiltersOutOfRangeBudget() {
        FakeLlm llm = FakeLlm.returning("""
                {"pace":"STANDARD","budgetMin":-100,"budgetMax":9999,"tags":[]}
                """);
        PreferenceParseService service = new PreferenceParseService(llm, mockTrips(2, "广州", "STANDARD"), mapper);

        PreferencesParseResultDto result = service.parse(1L, "x");

        assertThat(result.budgetMin()).isNull();
        assertThat(result.budgetMax()).isNull();
    }

    @Test
    void parseDropsBothBudgetsWhenMinGreaterThanMax() {
        FakeLlm llm = FakeLlm.returning("""
                {"pace":"STANDARD","budgetMin":500,"budgetMax":100,"tags":[]}
                """);
        PreferenceParseService service = new PreferenceParseService(llm, mockTrips(2, "广州", "STANDARD"), mapper);

        PreferencesParseResultDto result = service.parse(1L, "x");

        assertThat(result.budgetMin()).isNull();
        assertThat(result.budgetMax()).isNull();
    }

    @Test
    void parseLimitsTagsToFiveAndLength() {
        FakeLlm llm = FakeLlm.returning("""
                {"tags":["a","b","c","d","e","f","g",
                 "这个标签实在是太长了超过三十二个字符上限的应该被丢弃掉"]}
                """);
        PreferenceParseService service = new PreferenceParseService(llm, mockTrips(2, "广州", "STANDARD"), mapper);

        PreferencesParseResultDto result = service.parse(1L, "x");

        assertThat(result.tags()).hasSize(5);
        assertThat(result.tags()).containsExactly("a", "b", "c", "d", "e");
    }

    @Test
    void parseRejectsUnknownTrip() {
        FakeLlm llm = FakeLlm.notConfigured();
        TripAppService trips = mock(TripAppService.class);
        given(trips.get(any(), org.mockito.ArgumentMatchers.anyBoolean())).willReturn(null);
        PreferenceParseService service = new PreferenceParseService(llm, trips, mapper);

        assertThatThrownBy(() -> service.parse(99L, "随便"))
                .isInstanceOf(BizException.class);
    }

    @Test
    void standaloneParseDoesNotRequireTrip() {
        FakeLlm llm = FakeLlm.returning("""
                {"pace":"EASY","budgetMin":150,"budgetMax":250,"tags":["博物馆"]}
                """);
        TripAppService trips = mock(TripAppService.class);
        PreferenceParseService service = new PreferenceParseService(llm, trips, mapper);

        PreferencesParseResultDto result = service.parse("轻松点，喜欢博物馆，人均200左右");

        assertThat(result.degraded()).isFalse();
        assertThat(result.pace()).isEqualTo("EASY");
        assertThat(result.budgetMin()).isEqualTo(150);
        assertThat(result.tags()).containsExactly("博物馆");
        org.mockito.Mockito.verifyNoInteractions(trips);
    }

    @Test
    void templateCandidatesNeverUseCityNameAsPoi() {
        FakeLlm llm = FakeLlm.notConfigured();
        TripGenerateService service = new TripGenerateService(llm, mockTrips(1, "\u5e7f\u5dde", "STANDARD"), mapper);

        GenerateRespDto resp = service.generate(1L, null);

        assertThat(resp.candidates()).isNotEmpty();
        for (CandidateItemDto c : resp.candidates()) {
            assertThat(c.name()).isNotBlank();
            assertThat(c.name()).isNotEqualTo("\u5e7f\u5dde");
        }
        assertThat(resp.candidates().get(0).cityHint()).isEqualTo("\u5e7f\u5dde");
    }
    // ---------------------------------------------------------------- 生成候选

    @Test
    void generateDiscardsUnauthorizedFields() {
        FakeLlm llm = FakeLlm.returning("""
                {"candidates":[
                  {"dayNo":1,"orderNo":1,"name":"陈家祠","cityHint":"广州",
                   "durationMin":90,"environment":"INDOOR","startTime":"09:00"}
                ]}
                """);
        TripGenerateService service = new TripGenerateService(llm, mockTrips(2, "广州", "STANDARD"), mapper);

        GenerateRespDto resp = service.generate(1L, null);

        assertThat(resp.degraded()).isFalse();
        assertThat(resp.candidates()).hasSize(1);
        CandidateItemDto c = resp.candidates().get(0);
        assertThat(c.dayNo()).isEqualTo(1);
        assertThat(c.orderNo()).isEqualTo(1);
        assertThat(c.name()).isEqualTo("陈家祠");
        assertThat(c.cityHint()).isEqualTo("广州");
        // CandidateItemDto 只有 4 个字段，越权的 durationMin/environment/startTime 天然无法承载
        assertThat(CandidateItemDto.class.getRecordComponents()).hasSize(4);
    }

    @Test
    void generateDegradesToTemplateWhenLlmNotConfigured() {
        FakeLlm llm = FakeLlm.notConfigured();
        TripGenerateService service = new TripGenerateService(llm, mockTrips(2, "广州", "STANDARD"), mapper);

        GenerateRespDto resp = service.generate(1L, null);

        assertThat(resp.degraded()).isTrue();
        assertThat(resp.candidates()).isNotEmpty();
        // 模板候选确定性：两次结果完全一致
        GenerateRespDto again = service.generate(1L, null);
        assertThat(again.candidates()).isEqualTo(resp.candidates());
    }

    @Test
    void generateReturnsMergedPreferences() {
        FakeLlm llm = FakeLlm.notConfigured();
        TripGenerateService service = new TripGenerateService(llm, mockTrips(1, "广州", "STANDARD"), mapper);

        GenerateRespDto resp = service.generate(1L,
                new GenerateReq(new PreferencesOverrideDto("EASY", 50, 150, List.of("美食"))));

        assertThat(resp.preferences().pace()).isEqualTo("EASY");
        assertThat(resp.preferences().budgetMin()).isEqualTo(50);
        assertThat(resp.preferences().budgetMax()).isEqualTo(150);
        assertThat(resp.preferences().tags()).containsExactly("美食");
    }

    @Test
    void generateRejectsUnknownTrip() {
        FakeLlm llm = FakeLlm.notConfigured();
        TripAppService trips = mock(TripAppService.class);
        given(trips.get(any(), org.mockito.ArgumentMatchers.anyBoolean())).willReturn(null);
        TripGenerateService service = new TripGenerateService(llm, trips, mapper);

        assertThatThrownBy(() -> service.generate(99L, null))
                .isInstanceOf(BizException.class);
    }

    @Test
    void generateCapsDailyItemsToTen() {
        // 模型给了 12 项在同一天
        StringBuilder sb = new StringBuilder("{\"candidates\":[");
        for (int i = 1; i <= 12; i++) {
            if (i > 1) {
                sb.append(",");
            }
            sb.append("{\"dayNo\":1,\"orderNo\":").append(i)
                    .append(",\"name\":\"景点").append(i).append("\"}");
        }
        sb.append("]}");
        FakeLlm llm = FakeLlm.returning(sb.toString());
        TripGenerateService service = new TripGenerateService(llm, mockTrips(1, "广州", "STANDARD"), mapper);

        GenerateRespDto resp = service.generate(1L, null);

        long day1 = resp.candidates().stream().filter(c -> c.dayNo() == 1).count();
        assertThat(day1).isLessThanOrEqualTo(10);
    }

    @Test
    void generateFiltersOutOfRangeDayNo() {
        FakeLlm llm = FakeLlm.returning("""
                {"candidates":[
                  {"dayNo":1,"orderNo":1,"name":"A"},
                  {"dayNo":5,"orderNo":1,"name":"B"}
                ]}
                """);
        // 行程只有 2 天 → dayNo=5 越界被丢弃
        TripGenerateService service = new TripGenerateService(llm, mockTrips(2, "广州", "STANDARD"), mapper);

        GenerateRespDto resp = service.generate(1L, null);

        assertThat(resp.candidates()).hasSize(1);
        assertThat(resp.candidates().get(0).name()).isEqualTo("A");
    }

    @Test
    void generateWithoutTemplateFallbackReturns502WhenLlmUnavailable() {
        ConfigService cfg = mock(ConfigService.class);
        given(cfg.effective()).willReturn(EngineConfig.defaults());
        given(cfg.llmFallbackTemplate()).willReturn(false);
        TripGenerateService service = new TripGenerateService(
                FakeLlm.notConfigured(), mockTrips(1, "广州", "STANDARD"), mapper, cfg);

        assertThatThrownBy(() -> service.generate(1L, null))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.BAD_GATEWAY);
    }

    @Test
    void generateHonorsConfiguredMaxItemsPerDay() {
        StringBuilder sb = new StringBuilder("{\"candidates\":[");
        for (int i = 1; i <= 5; i++) {
            if (i > 1) {
                sb.append(",");
            }
            sb.append("{\"dayNo\":1,\"orderNo\":").append(i)
                    .append(",\"name\":\"景点").append(i).append("\"}");
        }
        sb.append("]}");
        ConfigService cfg = mock(ConfigService.class);
        given(cfg.effective()).willReturn(EngineConfig.builder().maxItemsPerDay(2).build());
        given(cfg.llmFallbackTemplate()).willReturn(true);
        TripGenerateService service = new TripGenerateService(
                FakeLlm.returning(sb.toString()), mockTrips(1, "广州", "STANDARD"), mapper, cfg);

        GenerateRespDto resp = service.generate(1L, null);

        assertThat(resp.candidates()).hasSize(2);
    }

    // ---------------------------------------------------------------- 导入

    @Test
    void pasteParserHonorsConfiguredMaxItemsPerDay() {
        assertThatThrownBy(() -> PasteTripParser.parse("Day 1：A → B → C", 2))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("超过 2 项");
    }

    @Test
    void importParsesDaysAndKeepsUserFields() {
        PasteTripParser.ParsedTrip parsed = PasteTripParser.parse("""
                Day 1：陈家祠 → 沙面
                说明：11-30 09:30 陈家祠（预约）
                """);

        assertThat(parsed.days()).hasSize(1);
        assertThat(parsed.flatItems()).hasSize(2);
        PasteTripParser.ParsedItem first = parsed.flatItems().get(0);
        assertThat(first.name()).isEqualTo("陈家祠");
        assertThat(first.requestedStartTime()).isEqualTo(java.time.LocalTime.of(9, 30));
        assertThat(first.fixedBooking()).isTrue();
    }

    @Test
    void importParsesInlineTimeRangeAndStripsAnnotation() {
        PasteTripParser.ParsedTrip parsed = PasteTripParser.parse(
                "Day 1：陈家祠 [说明: 10: 00-11: 00]→上下九步行街→沙面");

        assertThat(parsed.flatItems()).hasSize(3);
        PasteTripParser.ParsedItem first = parsed.flatItems().get(0);
        assertThat(first.name()).isEqualTo("陈家祠");
        assertThat(first.requestedStartTime()).isEqualTo(java.time.LocalTime.of(10, 0));
        assertThat(parsed.flatItems().get(1).name()).isEqualTo("上下九步行街");
        assertThat(parsed.flatItems().get(2).name()).isEqualTo("沙面");
    }

    @Test
    void importParsesInlineTimeBookingCommuteAndTransport() {
        PasteTripParser.ParsedTrip parsed = PasteTripParser.parse(
                "Day 1：陈家祠(09:30) → 广州塔（预约） → 永庆坊[声明通勤 25 分钟] → 沙面[步行]");

        PasteTripParser.ParsedItem first = parsed.flatItems().get(0);
        PasteTripParser.ParsedItem second = parsed.flatItems().get(1);
        PasteTripParser.ParsedItem third = parsed.flatItems().get(2);
        PasteTripParser.ParsedItem fourth = parsed.flatItems().get(3);

        assertThat(first.name()).isEqualTo("陈家祠");
        assertThat(first.requestedStartTime()).isEqualTo(java.time.LocalTime.of(9, 30));
        assertThat(second.name()).isEqualTo("广州塔");
        assertThat(second.fixedBooking()).isTrue();
        assertThat(third.name()).isEqualTo("永庆坊");
        assertThat(third.declaredCommuteMin()).isEqualTo(25);
        assertThat(fourth.name()).isEqualTo("沙面");
        assertThat(fourth.transportMode()).isEqualTo("WALKING");
    }

    @Test
    void importParsesInlineBareTimeRange() {
        PasteTripParser.ParsedItem item = PasteTripParser.parse(
                "Day 1：广州塔 [10:00-12:00]").flatItems().get(0);

        assertThat(item.name()).isEqualTo("广州塔");
        assertThat(item.requestedStartTime()).isEqualTo(java.time.LocalTime.of(10, 0));
    }

    @Test
    void importKeepsNonDirectiveParenthesesInName() {
        PasteTripParser.ParsedItem item = PasteTripParser.parse(
                "Day 1：南越王博物院(王宫展区)").flatItems().get(0);

        assertThat(item.name()).isEqualTo("南越王博物院(王宫展区)");
        assertThat(item.requestedStartTime()).isNull();
        assertThat(item.fixedBooking()).isNull();
    }

    @Test
    void noteWithWalkingStreetNameDoesNotBecomeWalkingTransport() {
        PasteTripParser.ParsedItem item = PasteTripParser.parse("""
                Day 1：上下九步行街
                说明：10:00 上下九步行街
                """).flatItems().get(0);

        assertThat(item.name()).isEqualTo("上下九步行街");
        assertThat(item.requestedStartTime()).isEqualTo(java.time.LocalTime.of(10, 0));
        assertThat(item.transportMode()).isNull();
    }

    @Test
    void importParsesMustVisitAndPassesThrough() {
        PasteTripParser.ParsedTrip parsed = PasteTripParser.parse(
                "Day 1：陈家祠[必去] → 沙面（必去）");
        PasteTripParser.ParsedItem first = parsed.flatItems().get(0);
        PasteTripParser.ParsedItem second = parsed.flatItems().get(1);

        assertThat(first.name()).isEqualTo("陈家祠");
        assertThat(first.mustVisit()).isTrue();
        assertThat(second.name()).isEqualTo("沙面");
        assertThat(second.mustVisit()).isTrue();

        TripImportService service = new TripImportService(mock(com.journey.application.TripItemAppService.class));
        com.journey.api.dto.TripItemsUpdateReq req = service.toUpdateReq(parsed);
        assertThat(req.items().get(0).mustVisit()).isTrue();
        assertThat(req.items().get(1).mustVisit()).isTrue();
    }

    @Test
    void importRejectsMalformedText() {
        assertThatThrownBy(() -> PasteTripParser.parse("随便写点东西"))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("第 1 行")
                .hasMessageContaining("无法识别字段");
    }

    @Test
    void importRejectsTooLongText() {
        String longText = "Day 1：" + "景".repeat(5001);
        assertThatThrownBy(() -> PasteTripParser.parse(longText))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("5000");
    }

    @Test
    void importReportsLineNumberForBadDayNumber() {
        assertThatThrownBy(() -> PasteTripParser.parse("""
                Day 1：A
                Day 9：B
                """))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("第 2 行")
                .hasMessageContaining("天序号");
    }

    @Test
    void importAcceptsFullWidthAndHalfWidth() {
        assertThat(PasteTripParser.parse("Day 1：A → B").days()).hasSize(1);
        assertThat(PasteTripParser.parse("第1天:A、B").days()).hasSize(1);
        assertThat(PasteTripParser.parse("Day1: A,B,C").flatItems()).hasSize(3);
    }

    @Test
    void importToUpdateReqBuildsDaysAndItems() {
        PasteTripParser.ParsedTrip parsed = PasteTripParser.parse("""
                Day 1：陈家祠 → 沙面
                Day 3：广州塔
                """);
        TripImportService service = new TripImportService(mock(com.journey.application.TripItemAppService.class));

        com.journey.api.dto.TripItemsUpdateReq req = service.toUpdateReq(parsed);

        // Day 2 自动补占位
        assertThat(req.days()).hasSize(3);
        assertThat(req.days().stream().map(com.journey.api.dto.TripItemsUpdateReq.DayInput::dayNo))
                .containsExactly(1, 2, 3);
        assertThat(req.items()).hasSize(3);
        assertThat(req.lock()).isFalse();  // v3: import 不锁定，保持 DRAFT
    }

    @Test
    void importParsesDeclaredCommute() {
        String text = "Day 1\uff1a\u9648\u5bb6\u7960 \u2192 \u6c99\u9762\n"
                + "\u8bf4\u660e\uff1a09:30 \u9648\u5bb6\u7960\uff08\u9884\u7ea6\uff09\u901a\u52e4 25 \u5206";
        PasteTripParser.ParsedTrip parsed = PasteTripParser.parse(text);

        PasteTripParser.ParsedItem first = parsed.flatItems().get(0);
        assertThat(first.requestedStartTime()).isEqualTo(java.time.LocalTime.of(9, 30));
        assertThat(first.fixedBooking()).isTrue();
        assertThat(first.declaredCommuteMin()).isEqualTo(25);
    }

    @Test
    void importParsesTransportMode() {
        String text = "Day 1\uff1a\u9648\u5bb6\u7960\n\u8bf4\u660e\uff1a09:30 \u9648\u5bb6\u7960 \u4ea4\u901a\uff1a\u6b65\u884c";
        PasteTripParser.ParsedTrip parsed = PasteTripParser.parse(text);

        assertThat(parsed.flatItems().get(0).transportMode()).isEqualTo("WALKING");
    }

    @Test
    void importPassesTransportModeThrough() {
        String text = "Day 1\uff1a\u9648\u5bb6\u7960\n\u8bf4\u660e\uff1a09:30 \u9648\u5bb6\u7960 \u6253\u8f66";
        PasteTripParser.ParsedTrip parsed = PasteTripParser.parse(text);
        TripImportService service = new TripImportService(mock(com.journey.application.TripItemAppService.class));

        com.journey.api.dto.TripItemsUpdateReq req = service.toUpdateReq(parsed);

        assertThat(req.items().get(0).transportMode()).isEqualTo("DRIVING");
    }

    @Test
    void importAcceptsCommuteOnlyNote() {
        String text = "Day 1\uff1a\u9648\u5bb6\u7960\n\u8bf4\u660e\uff1a\u901a\u52e4 15 \u5206";
        PasteTripParser.ParsedTrip parsed = PasteTripParser.parse(text);

        assertThat(parsed.flatItems().get(0).declaredCommuteMin()).isEqualTo(15);
    }
    @Test
    void clearTagsWhenEmptyArrayPassed() {
        FakeLlm llm = FakeLlm.notConfigured();
        TripGenerateService service = new TripGenerateService(llm, mockTrips(1, "广州", "STANDARD"), mapper);

        // 行程默认有 ["博物馆"]，显式传 [] 应清空
        GenerateRespDto resp = service.generate(1L,
                new GenerateReq(new PreferencesOverrideDto(null, null, null, List.of())));

        assertThat(resp.preferences().tags()).isEmpty();
    }

    @Test
    void nullTagsKeepsTripDefault() {
        FakeLlm llm = FakeLlm.notConfigured();
        TripGenerateService service = new TripGenerateService(llm, mockTrips(1, "广州", "STANDARD"), mapper);

        GenerateRespDto resp = service.generate(1L,
                new GenerateReq(new PreferencesOverrideDto("EASY", null, null, null)));

        assertThat(resp.preferences().tags()).containsExactly("博物馆");
    }

    @Test
    void importRejectsCommuteOutOfRange() {
        String text = "Day 1：陈家祠\n说明：通勤 999 分";
        assertThatThrownBy(() -> PasteTripParser.parse(text))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("第 2 行")
                .hasMessageContaining("通勤");
    }

    @Test
    void busWordMapsToTransportNotCommute() {
        // 「公交」是交通方式，不是通勤声明
        String text = "Day 1：陈家祠\n说明：09:30 陈家祠 公交";
        PasteTripParser.ParsedItem item = PasteTripParser.parse(text).flatItems().get(0);

        assertThat(item.transportMode()).isEqualTo("TRANSIT");
        assertThat(item.declaredCommuteMin()).isNull();
    }

    @Test
    void commuteWordWritesDeclaredCommute() {
        String text = "Day 1：陈家祠\n说明：通勤 25 分";
        PasteTripParser.ParsedItem item = PasteTripParser.parse(text).flatItems().get(0);

        assertThat(item.declaredCommuteMin()).isEqualTo(25);
        assertThat(item.transportMode()).isNull();
    }

    // ---------------------------------------------------------------- 辅助

    private TripAppService mockTrips(int days, String city, String pace) {
        TripAppService trips = mock(TripAppService.class);
        given(trips.get(any(), org.mockito.ArgumentMatchers.anyBoolean()))
                .willReturn(new TripDto(1L, city, null, days, pace, 0, 800,
                        List.of("博物馆"), null, "TRANSIT", null, null, null));
        return trips;
    }

    /** 可控的 fake LLM：不触网。 */
    private static final class FakeLlm implements LlmService {

        private final String json;
        private final boolean available;

        private FakeLlm(String json, boolean available) {
            this.json = json;
            this.available = available;
        }

        static FakeLlm returning(String json) {
            return new FakeLlm(json, true);
        }

        static FakeLlm notConfigured() {
            return new FakeLlm(null, false);
        }

        @Override
        public LlmResult completeJson(String prompt, double temperature) {
            if (!available) {
                return LlmResult.degraded(LlmResult.NOT_CONFIGURED);
            }
            return LlmResult.ok(json);
        }

        @Override
        public String modelId() {
            return "fake-model";
        }

        @Override
        public boolean available() {
            return available;
        }

        @Override
        public Duration timeout() {
            return Duration.ofSeconds(30);
        }
    }
}