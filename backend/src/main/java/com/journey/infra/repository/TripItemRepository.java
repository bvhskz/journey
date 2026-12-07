package com.journey.infra.repository;

import com.journey.infra.entity.TripItemEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;

public interface TripItemRepository extends JpaRepository<TripItemEntity, Long> {

    List<TripItemEntity> findByDayIdOrderByOrderNoAsc(Long dayId);

    /** 一次取回多天的所有项，供手工组装 TripDto 使用。 */
    List<TripItemEntity> findByDayIdInOrderByDayIdAscOrderNoAsc(Collection<Long> dayIds);

    long countByDayId(Long dayId);
}