package com.journey.application;

import com.journey.api.dto.FindingDto;
import com.journey.api.dto.RepairTraceDto;
import com.journey.api.dto.ReportDto;
import com.journey.api.error.BizException;
import com.journey.api.error.ErrorCode;
import org.springframework.stereotype.Service;

import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 报告导出（阶段五 5.3，契约 v5.0.0 {@code GET /api/trips/{id}/export}）。
 *
 * <h2>只读约束</h2>
 * <p>直接复用 {@link ReportAppService#getReport}：<b>只读 run 与 findings 快照</b>，
 * 不重算、不 join 当前行程/知识库。历史 run 导出的就是历史那份数据。
 *
 * <h2>安全</h2>
 * <p>所有动态文本一律经 {@link #escape} 转义；输出<b>不含脚本、不含外部资源</b>
 * （不引 CDN、不引图片外链），可离线打印。
 *
 * <h2>打印友好</h2>
 * <ul>
 *   <li>A4 纵向、黑白可读（不依赖彩色区分状态）</li>
 *   <li>{@code @media print} 隐藏控件、去掉交互元素</li>
 *   <li>表格行 {@code page-break-inside: avoid}，避免分页把一行截断</li>
 * </ul>
 */
@Service
public class ExportService {

    private static final DateTimeFormatter TS =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final ReportAppService reportAppService;

    public ExportService(ReportAppService reportAppService) {
        this.reportAppService = reportAppService;
    }

    /**
     * 生成打印用 HTML。
     *
     * @param tripId 行程 ID
     * @param runId  run ID，{@code null} 表示最近一次（与 report 一致）
     * @param format 导出格式；契约只支持 {@code print}，其余（含 {@code pdf}）→ 40001
     * @throws BizException 40001（格式不支持）、40401（行程/run 不存在）
     */
    public String renderHtml(Long tripId, Long runId, String format) {
        String fmt = (format == null || format.isBlank()) ? "print" : format.trim().toLowerCase();
        if (!"print".equals(fmt)) {
            throw new BizException(ErrorCode.BAD_REQUEST,
                    "不支持的导出格式：" + format + "（仅支持 print）");
        }

        ReportDto report = reportAppService.getReport(tripId, runId);

        StringBuilder html = new StringBuilder(4096);
        html.append("<!DOCTYPE html>\n<html lang=\"zh-CN\">\n<head>\n")
                .append("<meta charset=\"UTF-8\">\n")
                .append("<title>行程校验报告</title>\n")
                .append(STYLE)
                .append("</head>\n<body>\n");

        html.append("<header class=\"no-print\"><h1>行程校验报告</h1>")
                .append("<p class=\"hint\">本页可直接用浏览器打印（Ctrl/Cmd + P），"
                        + "不含脚本与外部资源。</p></header>\n");

        appendVersionBlock(html, report);
        appendSummary(html, report);
        appendScore(html, report);
        appendFindings(html, report);
        appendRepairTrace(html, report);

        html.append("<footer class=\"no-print\"><p>生成时间：")
                .append(escape(OffsetDateTime.now(ZoneId.systemDefault()).format(TS)))
                .append("</p></footer>\n");
        html.append("</body>\n</html>\n");
        return html.toString();
    }

    // ------------------------------------------------------------ 各区块

    /** 版本块六项（契约要求的最小集合）。 */
    private void appendVersionBlock(StringBuilder html, ReportDto report) {
        html.append("<section class=\"version\">\n<h2>版本信息</h2>\n<table class=\"kv\">\n");
        kv(html, "运行 ID", report.runId());
        kv(html, "行程 ID", report.tripId());
        kv(html, "规则集版本", report.rulesetVersion());
        kv(html, "配置哈希", report.configHash());
        kv(html, "运行状态", report.status());
        kv(html, "迭代轮数", report.iterations());
        html.append("</table>\n</section>\n");
    }

    /** 行程摘要：从 inputSnapshot 取天数、项目数、目的地。 */
    private void appendSummary(StringBuilder html, ReportDto report) {
        Map<String, Object> snap = report.inputSnapshot();
        List<Map<String, Object>> days = daysOf(snap);
        int itemCount = days.stream().mapToInt(d -> itemsOf(d).size()).sum();

        html.append("<section>\n<h2>行程摘要</h2>\n<table class=\"kv\">\n");
        Object destination = snap.get("destination");
        if (destination == null || String.valueOf(destination).isBlank()) {
            // 兼容旧快照/旧夹具中的 destinationCity 键
            destination = snap.get("destinationCity");
        }
        kv(html, "目的地",
                destination == null || String.valueOf(destination).isBlank() ? "-" : String.valueOf(destination));
        kv(html, "开始日期", String.valueOf(snap.getOrDefault("startDate", "-")));
        kv(html, "天数", days.size());
        kv(html, "项目数", itemCount);
        kv(html, "节奏", String.valueOf(snap.getOrDefault("pace", "-")));
        html.append("</table>\n</section>\n");
    }

    /** 评分与扣分明细。 */
    private void appendScore(StringBuilder html, ReportDto report) {
        long failCount = report.findings().stream()
                .filter(f -> "FAIL".equals(String.valueOf(f.level()))).count();
        long warnCount = report.findings().stream()
                .filter(f -> "WARN".equals(String.valueOf(f.level()))).count();
        int penaltySum = report.findings().stream()
                .filter(f -> f.penalty() != null)
                .mapToInt(FindingDto::penalty).sum();

        html.append("<section>\n<h2>评分</h2>\n<table class=\"kv\">\n");
        kv(html, "总分", report.score() == null ? "-" : report.score());
        kv(html, "FAIL 条数", failCount);
        kv(html, "WARN 条数", warnCount);
        kv(html, "扣分合计（未封顶）", penaltySum);
        html.append("</table>\n</section>\n");
    }

    /** 按天分组的 findings。 */
    private void appendFindings(StringBuilder html, ReportDto report) {
        Map<Integer, List<FindingDto>> byDay = new LinkedHashMap<>();
        for (FindingDto f : report.findings()) {
            int dayNo = (f.itemRef() == null || f.itemRef().dayNo() == null)
                    ? 0 : f.itemRef().dayNo();
            byDay.computeIfAbsent(dayNo, k -> new ArrayList<>()).add(f);
        }

        html.append("<section>\n<h2>校验明细</h2>\n");
        if (byDay.isEmpty()) {
            html.append("<p>（无明细）</p>\n");
        }
        for (Map.Entry<Integer, List<FindingDto>> e : byDay.entrySet()) {
            html.append("<h3>")
                    .append(e.getKey() == 0 ? "全局" : "第 " + e.getKey() + " 天")
                    .append("</h3>\n")
                    .append("<table class=\"findings\">\n<thead><tr>")
                    .append("<th>规则</th><th>级别</th><th>项目</th><th>扣分</th><th>封顶</th>")
                    .append("<th>说明</th></tr></thead>\n<tbody>\n");
            for (FindingDto f : e.getValue()) {
                String rule = f.ruleCode() == null ? "-" : f.ruleCode().getCode();
                String item = (f.itemRef() == null || f.itemRef().orderNo() == null)
                        ? "-" : ("d" + f.itemRef().dayNo() + "#" + f.itemRef().orderNo());
                html.append("<tr>")
                        .append("<td>").append(escape(rule)).append("</td>")
                        .append("<td>").append(escape(String.valueOf(f.level()))).append("</td>")
                        .append("<td>").append(escape(item)).append("</td>")
                        .append("<td>").append(f.penalty() == null ? "-" : f.penalty())
                        .append("</td>")
                        .append("<td>").append(Boolean.TRUE.equals(f.capped()) ? "是" : "否")
                        .append("</td>")
                        .append("<td>").append(escape(nullToDash(f.suggestion()))).append("</td>")
                        .append("</tr>\n");
            }
            html.append("</tbody>\n</table>\n");
        }
        html.append("</section>\n");
    }

    /** 修正轨迹。 */
    private void appendRepairTrace(StringBuilder html, ReportDto report) {
        html.append("<section>\n<h2>修正轨迹</h2>\n");
        if (report.repairTrace() == null || report.repairTrace().isEmpty()) {
            html.append("<p>本次校验未执行自动修正。</p>\n</section>\n");
            return;
        }
        html.append("<table class=\"trace\">\n<thead><tr>")
                .append("<th>轮次</th><th>动作</th><th>目标</th>")
                .append("<th>FAIL 前→后</th><th>评分前→后</th><th>结果</th><th>说明</th>")
                .append("</tr></thead>\n<tbody>\n");
        for (RepairTraceDto t : report.repairTrace()) {
            String target = t.targetItem() == null ? "-"
                    : ("d" + t.targetItem().dayNo() + "#" + t.targetItem().orderNo());
            html.append("<tr>")
                    .append("<td>").append(t.iteration()).append("</td>")
                    .append("<td>").append(escape(String.valueOf(t.actionCode()))).append("</td>")
                    .append("<td>").append(escape(target)).append("</td>")
                    .append("<td>").append(t.failCountBefore()).append(" → ")
                    .append(t.failCountAfter()).append("</td>")
                    .append("<td>").append(t.scoreBefore()).append(" → ")
                    .append(t.scoreAfter()).append("</td>")
                    .append("<td>").append(Boolean.TRUE.equals(t.accepted()) ? "接受" : "回滚/降级")
                    .append("</td>")
                    .append("<td>").append(escape(nullToDash(t.reason()))).append("</td>")
                    .append("</tr>\n");
        }
        html.append("</tbody>\n</table>\n</section>\n");
    }

    // ------------------------------------------------------------ 工具

    private static void kv(StringBuilder html, String key, Object value) {
        html.append("<tr><th>").append(escape(key)).append("</th><td>")
                .append(escape(nullToDash(value))).append("</td></tr>\n");
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> daysOf(Map<String, Object> snapshot) {
        Object days = snapshot == null ? null : snapshot.get("days");
        if (!(days instanceof List<?> list)) {
            return List.of();
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object d : list) {
            if (d instanceof Map<?, ?> m) {
                out.add((Map<String, Object>) m);
            }
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> itemsOf(Map<String, Object> day) {
        Object items = day.get("items");
        if (!(items instanceof List<?> list)) {
            return List.of();
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object i : list) {
            if (i instanceof Map<?, ?> m) {
                out.add((Map<String, Object>) m);
            }
        }
        return out;
    }

    private static String nullToDash(Object v) {
        return v == null ? "-" : String.valueOf(v);
    }

    /** HTML 转义：所有动态文本都必须走这里，防止快照里的用户输入破坏文档结构。 */
    static String escape(String raw) {
        if (raw == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(raw.length() + 16);
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            switch (ch) {
                case '&' -> sb.append("&amp;");
                case '<' -> sb.append("&lt;");
                case '>' -> sb.append("&gt;");
                case '"' -> sb.append("&quot;");
                case '\'' -> sb.append("&#39;");
                default -> sb.append(ch);
            }
        }
        return sb.toString();
    }

    /** 打印样式：A4、黑白友好、隐藏控件、表格不跨页截断。 */
    private static final String STYLE = """
            <style>
              @page { size: A4 portrait; margin: 16mm; }
              body { font-family: -apple-system, "Segoe UI", "Microsoft YaHei", sans-serif;
                     color: #111; font-size: 12px; line-height: 1.5; }
              h1 { font-size: 20px; margin: 0 0 4px; }
              h2 { font-size: 15px; margin: 18px 0 6px; border-bottom: 1px solid #333;
                   padding-bottom: 3px; }
              h3 { font-size: 13px; margin: 12px 0 4px; }
              .hint { color: #555; margin: 0 0 12px; }
              table { width: 100%; border-collapse: collapse; margin-bottom: 10px; }
              th, td { border: 1px solid #999; padding: 4px 6px; text-align: left;
                       vertical-align: top; }
              th { background: #eee; font-weight: 600; }
              table.kv th { width: 32%; }
              tr { page-break-inside: avoid; }
              thead { display: table-header-group; }
              footer { margin-top: 20px; color: #666; font-size: 11px; }
              @media print {
                .no-print { display: none !important; }
                body { font-size: 11px; }
              }
            </style>
            """;
}