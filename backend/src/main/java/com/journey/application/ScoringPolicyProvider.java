package com.journey.application;

import com.journey.domain.validation.engine.EngineConfig;
import com.journey.domain.validation.repair.ScoringPolicy;
import org.springframework.stereotype.Component;

/**
 * 修正引擎依赖的配置与会话级对象提供者（4.3 的胶水层）。
 *
 * <p><b>为什么单独成类</b>：
 * <ul>
 *   <li>{@link ScoringPolicy} 是无状态纯函数对象，但需要与 A 的评分口径保持一致——
 *       集中在一处创建，避免各处 new 出来口径漂移。</li>
 *   <li>{@link EngineConfig} 是运行时配置（规则开关、阈值），必须取当前生效值，
 *       不能缓存成字段，否则配置热更新后修正引擎还用旧值。</li>
 *   <li>{@link ReplacementCandidateLibrary} 是 {@code @Component}，注入即可。</li>
 * </ul>
 */
@Component
public class ScoringPolicyProvider {

    private final ConfigService configService;
    private final ReplacementCandidateLibrary replacementCandidateLibrary;

    public ScoringPolicyProvider(ConfigService configService,
                                 ReplacementCandidateLibrary replacementCandidateLibrary) {
        this.configService = configService;
        this.replacementCandidateLibrary = replacementCandidateLibrary;
    }

    /** 当前生效的引擎配置（每次取最新，支持热更新）。 */
    public EngineConfig engineConfig() {
        return configService.effective();
    }

    /**
     * 按<b>当前</b>配置新建评分策略（热生效入口）。
     *
     * <p>普通校验（{@code ValidationJobRunner}）与修正任务（{@code RepairJobRunner}）
     * 在每次执行时调用它并传入 {@code RepairEngine}，reload 后下一次运行即用新封顶；
     * 不再暴露启动期固定封顶的单例 Bean，避免「展示新值、实际用旧封顶」。
     */
    public ScoringPolicy scoringPolicyNow() {
        return new ScoringPolicy(configService.scoreCapDay(), configService.scoreCapTrip());
    }

    /** 替换候选库（A 的 4.4，读 classpath:/demo/replacement_candidates.json）。 */
    public ReplacementCandidateLibrary replacementCandidateLibrary() {
        return replacementCandidateLibrary;
    }
}
