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
     * 评分策略单例。
     *
     * <p>作为 {@code @Bean} 暴露，让普通校验（ValidationJobRunner）与修正引擎
     * （RepairJobRunner）注入同一个实例，保证两次运行的评分口径完全一致。
     */
    @org.springframework.context.annotation.Bean
    public ScoringPolicy scoringPolicy() {
        // 阶段五 5.3：封顶条数从配置读，report.score-cap-day / score-cap-trip 真正生效。
        // 注意这是【单例】——reload 后封顶不会自动变。为支持热生效，
        // 消费方应改用 scoringPolicyNow()（每次按当前配置新建）。
        return new ScoringPolicy(configService.scoreCapDay(), configService.scoreCapTrip());
    }

    /**
     * 按<b>当前</b>配置新建评分策略（热生效入口）。
     *
     * <p>普通校验与修正任务在每次执行时调用它，reload 后下一次运行即用新封顶。
     */
    public ScoringPolicy scoringPolicyNow() {
        return new ScoringPolicy(configService.scoreCapDay(), configService.scoreCapTrip());
    }

    /** 替换候选库（A 的 4.4，读 classpath:/demo/replacement_candidates.json）。 */
    public ReplacementCandidateLibrary replacementCandidateLibrary() {
        return replacementCandidateLibrary;
    }
}