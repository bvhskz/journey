package com.journey.domain.validation.repair;

import com.journey.domain.validation.model.PlanItem;

import java.util.List;

/**
 * 替换候选来源（领域接口）：按目标行程项给出有序候选列表。
 *
 * <p>实现方负责把 B-4.6 候选库等数据映射为 {@link RepairCandidate}；
 * 领域引擎不直接做文件 IO。
 */
public interface RepairCandidateSource {

    /**
     * 返回该行程项可用的替换候选（按优先级排序）；无候选返回空列表。
     */
    List<RepairCandidate> candidatesFor(PlanItem item);

    static RepairCandidateSource empty() {
        return item -> List.of();
    }
}
