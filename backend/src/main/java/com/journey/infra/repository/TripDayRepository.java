package com.journey.infra.repository;

import com.journey.infra.entity.TripDayEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface TripDayRepository extends JpaRepository<TripDayEntity, Long> {

    List<TripDayEntity> findByTripIdOrderByOrderNoAsc(Long tripId);

    long countByTripId(Long tripId);
}