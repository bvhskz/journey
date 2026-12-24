package com.journey.api;

import com.journey.api.dto.FindingDto;
import com.journey.api.dto.RepairTraceDto;
import com.journey.api.dto.ReportDto;
import com.journey.api.error.BizException;
import com.journey.api.error.ErrorCode;
import com.journey.application.ExportService;
import com.journey.application.ReportAppService;
import com.journey.domain.enums.FindingLevel;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 报告导出（阶段五 5.3，契约 v5.0.0 {@code GET /api/trips/{id}/export}）。
 *
 * <p>用 mock 的 {@link ReportAppService} 喂一份固定报告，验证：
 * <ul>
 *   <li>只支持 {@code print}，其余（含 {@code pdf}）→ 40001</li>
 *   <li>输出含版本块六项、行程摘要、评分、按天 findings、修正轨迹</li>
 *   <li>{@code repairTrace} 为空时给出「未执行自动修正」空态</li>
 *   <li><b>所有动态文本 HTML 转义</b>（防注入）</li>
 *   <li>不含 {@code <script>}、不含外部资源</li>
 *   <li>打印样式：A4、隐藏控件、行不跨页</li>
 * </ul>
 */
class ExportServiceTest {

    private final ReportAppService reportAppService = mock(ReportAppService.class);
    private final ExportService service = new ExportService(reportAppService);

    @Test
    void rejectsUnsupportedFormat() {
        assertThatThrownBy(() -> service.renderHtml(1L, null, "pdf"))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.BAD_REQUEST);
    }

    @Test
    void defaultsToPrintWhenFormatMissing() {
        when(reportAppService.getReport(any(), any())).thenReturn(sampleReport(List.of()));

        String html = service.renderHtml(1L, null, null);

        assertThat(html).contains("<!DOCTYPE html>").contains("行程校验报告");
    }

    @Test
    void containsVersionBlockAndSummary() {
        when(reportAppService.getReport(any(), any())).thenReturn(sampleReport(List.of()));

        String html = service.renderHtml(1L, null, "print");

        // 版本块六项
        assertThat(html).contains("运行 ID").contains("行程 ID")
                .contains("规则集版本").contains("配置哈希")
                .contains("运行状态").contains("迭代轮数");
        // 行程摘要
        assertThat(html).contains("行程摘要").contains("广州");
        // 评分
        assertThat(html).contains("评分").contains("88");
    }

    @Test
    void rendersFindingsGroupedByDay() {
        when(reportAppService.getReport(any(), any())).thenReturn(sampleReport(List.of()));

        String html = service.renderHtml(1L, null, "print");

        assertThat(html).contains("校验明细");
        assertThat(html).contains("第 1 天");
        assertThat(html).contains("R2.3");
        assertThat(html).contains("FAIL");
    }

    @Test
    void emptyTraceShowsPlaceholder() {
        when(reportAppService.getReport(any(), any())).thenReturn(sampleReport(List.of()));

        String html = service.renderHtml(1L, null, "print");

        assertThat(html)
                .as("未修正应在轨迹区块给出空态文案")
                .contains("本次校验未执行自动修正");
    }

    @Test
    void rendersTraceRoundsWhenPresent() {
        // RepairTraceDto 的 weightedPenalty 是 BigDecimal，其余计数是 Integer
        when(reportAppService.getReport(any(), any())).thenReturn(sampleReport(List.of(
                new RepairTraceDto(
                        1,
                        com.journey.domain.enums.ActionCode.MOVE_TO_OPEN,
                        new com.journey.api.dto.ItemRefDto(1, 1),
                        1, 0,
                        new java.math.BigDecimal("12"), new java.math.BigDecimal("0"),
                        88, 100, true, "移至 15:00 开放段"))));

        String html = service.renderHtml(1L, null, "print");

        assertThat(html).contains("修正轨迹").contains("MOVE_TO_OPEN")
                .contains("移至 15:00 开放段").contains("接受");
    }

    @Test
    void escapesHtmlInDynamicText() {
        // 恶意/意外的用户输入：POI 名里带标签
        ReportDto report = new ReportDto(
                7L, 1L, "1.0.0", "abc", 88,
                com.journey.domain.enums.RunStatus.NOT_CONVERGED, 0,
                List.of(new FindingDto(
                        new com.journey.api.dto.ItemRefDto(1, 1),
                        com.journey.domain.enums.RuleCode.R2_3, "1.0.0", FindingLevel.FAIL,
                        Map.of(), "<script>alert('xss')</script>", 12, false, null)),
                List.of(),
                Map.of("destinationCity", "<img src=x onerror=alert(1)>",
                        "startDate", "2026-12-15",
                        "days", List.of(Map.of("dayNo", 1, "items", List.of()))),
                Map.of(), Map.of());
        when(reportAppService.getReport(any(), any())).thenReturn(report);

        String html = service.renderHtml(1L, null, "print");

        assertThat(html)
                .as("动态文本必须转义，不能出现可执行的标签")
                .doesNotContain("<script>alert")
                .doesNotContain("<img src=x");
        assertThat(html).contains("&lt;script&gt;").contains("&lt;img");
    }

    @Test
    void hasNoScriptOrExternalResources() {
        when(reportAppService.getReport(any(), any())).thenReturn(sampleReport(List.of()));

        String html = service.renderHtml(1L, null, "print");

        assertThat(html)
                .as("导出页不得含脚本")
                .doesNotContain("<script");
        assertThat(html)
                .as("导出页不得引外部资源（离线可打印）")
                .doesNotContain("http://")
                .doesNotContain("https://");
    }

    @Test
    void hasPrintStyles() {
        when(reportAppService.getReport(any(), any())).thenReturn(sampleReport(List.of()));

        String html = service.renderHtml(1L, null, "print");

        assertThat(html).contains("@page").contains("A4");
        assertThat(html)
                .as("打印时隐藏控件区")
                .contains("@media print")
                .contains(".no-print");
        assertThat(html)
                .as("表格行不得跨页截断")
                .contains("page-break-inside: avoid");
    }

    @Test
    void passesRunIdThrough() {
        // 断言「导出的是指定那个 run」：mock 按 (tripId, runId) 返回带该 runId 的报告
        ReportDto report = new ReportDto(
                42L, 1L, "1.0.0", "abc123", 88,
                com.journey.domain.enums.RunStatus.CONVERGED, 1,
                List.of(),
                List.of(),
                Map.of("destinationCity", "广州", "startDate", "2026-12-15",
                        "days", List.of(Map.of("dayNo", 1, "items", List.of()))),
                Map.of(), Map.of());
        when(reportAppService.getReport(eq(1L), eq(42L))).thenReturn(report);

        String html = service.renderHtml(1L, 42L, "print");

        assertThat(html)
                .as("版本块里的运行 ID 必须是传入的 42")
                .contains("42");
    }

    @Test
    void rendersDestinationFromSnapshotDestinationKey() {
        // 生产 inputSnapshot 使用 destination 键（旧快照/夹具才用 destinationCity）；TC-M9-05 回归
        ReportDto report = new ReportDto(
                7L, 1L, "1.0.0", "abc123", 88,
                com.journey.domain.enums.RunStatus.NOT_CONVERGED, 0,
                List.of(),
                List.of(),
                Map.of("destination", "深圳", "startDate", "2026-12-15", "pace", "STANDARD",
                        "days", List.of(Map.of("dayNo", 1, "items", List.of()))),
                Map.of(), Map.of());
        when(reportAppService.getReport(any(), any())).thenReturn(report);

        String html = service.renderHtml(1L, null, "print");

        assertThat(html).contains("<tr><th>目的地</th><td>深圳</td></tr>");
    }

    // ------------------------------------------------------------ fixture

    private static ReportDto sampleReport(List<RepairTraceDto> trace) {
        return new ReportDto(
                7L, 1L, "1.0.0", "abc123", 88,
                com.journey.domain.enums.RunStatus.NOT_CONVERGED, 0,
                List.of(new FindingDto(
                        new com.journey.api.dto.ItemRefDto(1, 1),
                        com.journey.domain.enums.RuleCode.R2_3, "1.0.0", FindingLevel.FAIL,
                        Map.of(), "移至开放时段", 12, false, "CATEGORY")),
                trace,
                Map.of("destinationCity", "广州", "startDate", "2026-12-15", "pace", "STANDARD",
                        "days", List.of(Map.of("dayNo", 1, "items",
                                List.of(Map.of("amapPoiId", "B00140UHIZ"))))),
                Map.of(), Map.of());
    }
}