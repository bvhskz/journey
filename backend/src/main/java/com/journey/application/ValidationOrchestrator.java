package com.journey.application;

import com.journey.api.dto.FindingDto;

import java.util.List;

/**
 * 校验编排器接缝。
 *
 * <p><b>2.4 的职责边界</b>：本阶段只把「任务链」跑通——建任务、推进状态、落库、出报告，
 * 不实现任何校验规则。真正的 R1–R4 判定由 A 的 2.5（ScheduleEngine / RuleSet）提供，
 * 在 2.7 接入时替换本接口的实现，<b>不影响 Controller 与状态机</b>。
 *
 * <p>实现类必须是无状态的：输入为输入快照，输出为发现列表，不得修改行程。
 */
public interface ValidationOrchestrator {

    /** 规则集版本，写入 validation_job / validation_run。 */
    String rulesetVersion();

    /** 配置哈希，写入 validation_run.config_hash。 */
    String configHash();

    /**
     * 对一次输入快照执行校验，返回发现列表。
     *
     * @param snapshot 输入快照（TripInput 的 JSON 文本）
     * @return 发现列表；无发现时返回空列表
     */
    List<FindingDto> validate(String snapshot);
}