package com.journey.infra.repository;

import com.journey.infra.entity.TripEntity;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * 行程仓储。
 *
 * <p>注意：<b>不要</b>在本仓储上写 JOIN FETCH {@code dayPlans} 与 {@code dayPlans.items}
 * 的查询 —— Hibernate 禁止同时 fetch 两个 List 集合（{@code MultipleBagFetchException}）。
 * 关联数据由 {@code TripAppService} 分步查询后手工组装。
 */
public interface TripRepository extends JpaRepository<TripEntity, Long> {
}