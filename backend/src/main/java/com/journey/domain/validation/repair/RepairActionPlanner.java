package com.journey.domain.validation.repair;

import com.journey.domain.enums.ActionCode;
import com.journey.domain.validation.model.Finding;
import com.journey.domain.validation.model.TripInput;

import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * 修正动作规划接缝：按动作类型给出下一次尝试。
 *
 * <p>生产实现为 {@link RepairPlanner}；引擎只依赖本接口，便于护栏/迭代测试。
 */
@FunctionalInterface
public interface RepairActionPlanner {

    Optional<PlannedAttempt> plan(ActionCode actionCode,
                                  TripInput trip,
                                  List<Finding> findings,
                                  Set<String> rejectedSignatures);
}
