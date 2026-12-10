package com.journey.application;

import com.journey.domain.validation.data.RuleDataProvider;

/**
 * 规则参考数据的「一次性快照」来源。
 *
 * <p>一次校验只调用 {@link #snapshotProvider()} <b>一次</b>，拿到只读快照后交给规则引擎，
 * 引擎内部不再访问数据库（详见《D-2.7 交接说明》§2，「避免 N+1」）。
 *
 * <p>之所以是接口而非直接用 {@code JpaRuleDataProvider}：
 * <ul>
 *   <li>单测可注入内存实现（如 {@code ValidationFixtures.FakeData}），不必连库</li>
 *   <li>编排器只依赖「能给出快照」这一能力，符合依赖倒置</li>
 *   <li>将来换成 AMap 实时数据源时，加一个实现即可，不动编排器</li>
 * </ul>
 */
public interface RuleDataSnapshotSource {

    /**
     * 返回本次校验要用的只读数据提供方。
     *
     * <p>实现方负责一次性加载全部参考数据；返回值应<b>不做任何 IO</b>。
     */
    RuleDataProvider snapshotProvider();
}