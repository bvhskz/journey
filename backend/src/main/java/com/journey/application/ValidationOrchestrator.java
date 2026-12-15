package com.journey.application;

/**
 * 校验编排器接缝。
 *
 * <p><b>2.7 起由 {@code RuleSetOrchestrator} 实现</b>：解析输入快照 → 调用 2.5 的
 * {@code ValidationEngine} → 映射为契约 DTO，并给出报告快照与数据源版本。
 *
 * <p>实现类必须是无状态的：输入为输入快照，输出为 {@link ValidationOutcome}，
 * 不得修改行程实体。
 */
public interface ValidationOrchestrator {

    /** 规则集版本，写入 validation_job / validation_run。 */
    String rulesetVersion();

    /** 配置哈希，写入 validation_run.config_hash。 */
    String configHash();

    /** 数据源版本块（供修正任务写新 run 的 datasource_versions）。 */
    java.util.Map<String, Object> datasourceVersions();

    /**
     * 对一次输入快照执行校验。
     *
     * <p>{@code sink} 用于按真实步骤上报阶段；实现方应在数据加载完成、调度完成、
     * 规则判定完成时分别回调，使轮询能观测到阶段推进。
     *
     * @param snapshot 输入快照（完整 TripInput 的 JSON 文本）
     * @param sink     阶段回调；可为 {@link StageSink#NOOP}
     * @return 发现列表 + 报告快照 + 数据源版本
     */
    ValidationOutcome validate(String snapshot, StageSink sink);

    /**
     * 构造与校验任务同一套的 RuleDataProvider（修正引擎复用）。
     *
     * <p>默认返回本地快照 provider；实现类可叠加联网装饰器。
     * 放在接口上是为了让测试能整体 mock 编排器而不破坏类型。
     */
    default com.journey.domain.validation.data.RuleDataProvider buildScopedDataProvider() {
        throw new UnsupportedOperationException("buildScopedDataProvider not implemented");
    }
}