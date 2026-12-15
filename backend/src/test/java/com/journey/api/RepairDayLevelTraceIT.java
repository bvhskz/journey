package com.journey.api;

import com.journey.api.dto.ReportDto;
import com.journey.application.ReportAppService;
import com.journey.api.dto.RepairTraceDto;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 轨迹的<b>日级动作</b>与<b>极值</b>表达（4.8 任务书 §2「trace 完整性」）。
 *
 * <p><b>REOPTIMIZE_ROUTE 是日级动作</b>：契约要求 {@code targetItem={dayNo, 0}}、
 * {@code targetItemId=null}。这不是「第 0 个项」，而是「这一整天」的约定写法。
 *
 * <p><b>为什么用库内注入而不是构造完整场景</b>：REOPTIMIZE_ROUTE 的前置条件是
 * R3.1 WARN + 2-opt 可优化，构造稳定场景成本高、且依赖通勤 fixture 细节。
 * 而本用例要验证的是<b>「落库 → 读取 → 投影」这条链路对日级 target 的处理</b>，
 * 这部分与引擎如何产生该动作无关——直接往 repair_trace 写一条日级记录，
 * 调 ReportAppService 读出来比对，覆盖更精准（也不会因引擎策略变化而失效）。
 */
@SpringBootTest
@ActiveProfiles("mysql-it")
@TestPropertySource(properties = {
        "rules.switches.R1.1=false",
        "rules.switches.R1.2=false",
        "rules.switches.R2.1=false",
        "rules.switches.R2.2=false"
})
class RepairDayLevelTraceIT {

    @Autowired
    private ReportAppService reportAppService;
    @Autowired
    private JdbcTemplate jdbc;

    /**
     * 日级动作 {@code REOPTIMIZE_ROUTE}：{@code targetItem={dayNo,0}}、{@code targetItemId=null}。
     */
    @Test
    void dayLevelActionProjectsDayNoZeroOrderNo() {
        // 复用库里已有的任意 run（只要能被 ReportAppService 读到）
        Long runId = jdbc.queryForObject(
                "SELECT run_id FROM validation_finding LIMIT 1", Long.class);
        assertThat(runId).as("前置：需要一个可读的 run").isNotNull();

        int before = reportAppService.getReport(
                jdbc.queryForObject("SELECT trip_id FROM validation_run WHERE id = ?",
                        Long.class, runId), runId).repairTrace().size();

        // 注入一条日级轨迹：target_day_no=2、target_order_no=0、target_item_id=NULL
        jdbc.update("INSERT INTO repair_trace "
                        + "(run_id, iteration, action_code, target_item_id, target_day_no, "
                        + "target_order_no, state_hash, fail_count_before, fail_count_after, "
                        + "weighted_penalty_before, weighted_penalty_after, "
                        + "score_before, score_after, accepted, reason, created_at) "
                        + "VALUES (?, ?, 'REOPTIMIZE_ROUTE', NULL, 2, 0, ?, "
                        + "1, 1, 12, 12, 88, 88, 0, '2-opt 未严格改善，回滚', NOW())",
                runId, 99, "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef");

        Long tripId = jdbc.queryForObject(
                "SELECT trip_id FROM validation_run WHERE id = ?", Long.class, runId);
        ReportDto report = reportAppService.getReport(tripId, runId);

        List<RepairTraceDto> dayLevel = report.repairTrace().stream()
                .filter(t -> t.iteration() == 99)
                .toList();
        assertThat(dayLevel).as("注入的日级轨迹应被读出").hasSize(1);

        RepairTraceDto trace = dayLevel.get(0);
        assertThat(trace.actionCode().name()).isEqualTo("REOPTIMIZE_ROUTE");
        assertThat(trace.targetItem())
                .as("日级动作的 targetItem 不能为 null（契约写成 {dayNo,0}）")
                .isNotNull();
        assertThat(trace.targetItem().dayNo())
                .as("REOPTIMIZE_ROUTE 的 targetItem.dayNo 是目标天")
                .isEqualTo(2);
        assertThat(trace.targetItem().orderNo())
                .as("REOPTIMIZE_ROUTE 是日级动作，orderNo 约定为 0")
                .isZero();
        assertThat(trace.accepted()).as("回滚轮 accepted=false").isFalse();
        assertThat(trace.reason())
                .as("reason 原样保留引擎的描述，不被 actionCode 覆盖")
                .isEqualTo("2-opt 未严格改善，回滚");

        // 清理，避免污染其他用例
        jdbc.update("DELETE FROM repair_trace WHERE run_id = ? AND iteration = ?", runId, 99);

        assertThat(reportAppService.getReport(tripId, runId).repairTrace())
                .as("清理后应恢复原有条数")
                .hasSize(before);
    }

    /**
     * 两列都为空 → {@code targetItem=null}（例如纯日级之外的全局动作）。
     *
     * <p>与上面的日级动作区分开：只有 {@code target_day_no} 与
     * {@code target_order_no} <b>都</b>为 NULL 才投影为 null。
     */
    @Test
    void bothTargetColumnsNullProjectsNullTarget() {
        Long runId = jdbc.queryForObject(
                "SELECT run_id FROM validation_finding LIMIT 1", Long.class);
        Long tripId = jdbc.queryForObject(
                "SELECT trip_id FROM validation_run WHERE id = ?", Long.class, runId);

        jdbc.update("INSERT INTO repair_trace "
                        + "(run_id, iteration, action_code, target_item_id, target_day_no, "
                        + "target_order_no, state_hash, fail_count_before, fail_count_after, "
                        + "weighted_penalty_before, weighted_penalty_after, "
                        + "score_before, score_after, accepted, reason, created_at) "
                        + "VALUES (?, ?, 'DELETE_ITEM', NULL, NULL, NULL, ?, "
                        + "1, 0, 12, 0, 88, 100, 1, '删除后收敛', NOW())",
                runId, 98, "fedcba9876543210fedcba9876543210fedcba9876543210fedcba9876543210");

        ReportDto report = reportAppService.getReport(tripId, runId);
        RepairTraceDto trace = report.repairTrace().stream()
                .filter(t -> t.iteration() == 98)
                .findFirst()
                .orElseThrow();

        assertThat(trace.targetItem()).as("两列都为空 → targetItem=null").isNull();
        assertThat(trace.scoreBefore()).isEqualTo(88);
        assertThat(trace.scoreAfter()).isEqualTo(100);
        assertThat(trace.accepted()).isTrue();

        jdbc.update("DELETE FROM repair_trace WHERE run_id = ? AND iteration = ?", runId, 98);
    }
}