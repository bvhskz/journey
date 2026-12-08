package com.journey.infra.repository;

import com.journey.infra.entity.TripDayEntity;
import com.journey.infra.entity.TripEntity;
import com.journey.infra.entity.TripItemEntity;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.test.context.ActiveProfiles;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 仓储集成测试：需要真实 MySQL，<b>不进默认 CI 测试集</b>。
 *
 * <p>按《编码实施计划》§3.3，CI 无数据库，故以 {@code @Tag("mysql")}、
 * {@code mysql-it} profile 与 {@code *IT} 类名三重隔离。
 *
 * <p><b>如何执行</b>（Surefire 默认不扫描 {@code *IT} 结尾的类，{@code -Dgroups} 不会扩大扫描范围）：
 * <pre>
 * cd backend
 * mvn test -Dtest=TripRepositoryIT
 * </pre>
 * 连接参数取 {@code application-mysql-it.yml} 的默认值（本机 journey 库），
 * 也可用环境变量 DB_URL / DB_USERNAME / DB_PASSWORD 覆盖。
 *
 * <p>本测试同时承担 {@code ddl-auto=validate} 的实体-表一致性校验：
 * 实体字段类型与 V1/V3 建表不一致时会直接启动失败。
 */
@Tag("mysql")
@DataJpaTest
@ActiveProfiles("mysql-it")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class TripRepositoryIT {

    @Autowired
    private TripRepository tripRepository;

    @Autowired
    private TripDayRepository tripDayRepository;

    @Autowired
    private TripItemRepository tripItemRepository;

    @Test
    void persistsTripWithDaysAndItemsAndReadsThemBack() {
        TripEntity trip = new TripEntity();
        trip.setDestination("广州");
        trip.setStartDate(LocalDate.of(2026, 12, 12));
        trip.setDays(2);
        trip.setPace("STANDARD");
        trip.setBudgetMin(100);
        trip.setBudgetMax(300);
        trip.setTransportMode("TRANSIT");
        trip.setStatus("DRAFT");
        trip.setCreatedAt(LocalDateTime.now());
        trip.setTags("[\"博物馆\",\"历史街区\"]");
        trip.setOrigin("{\"name\":\"广州南站\"}");

        TripDayEntity day1 = new TripDayEntity(LocalDate.of(2026, 12, 12), LocalTime.of(9, 0), 1);
        day1.addItem(new TripItemEntity("陈家祠", 1, 90, "poi_category_rule@v1", "INDOOR", "1.0.0"));
        TripDayEntity day2 = new TripDayEntity(LocalDate.of(2026, 12, 13), LocalTime.of(9, 0), 2);
        day2.addItem(new TripItemEntity("广州塔", 1, 90, "poi_category_rule@v1", "INDOOR", "1.0.0"));

        trip.addDayPlan(day1);
        trip.addDayPlan(day2);

        TripEntity saved = tripRepository.saveAndFlush(trip);
        assertThat(saved.getId()).isNotNull();

        // 第 1 步：查 trip
        TripEntity loadedTrip = tripRepository.findById(saved.getId()).orElseThrow();
        assertThat(loadedTrip.getDestination()).isEqualTo("广州");

        // 第 2 步：查 trip_day（按 orderNo 升序）
        List<TripDayEntity> days = tripDayRepository.findByTripIdOrderByOrderNoAsc(saved.getId());
        assertThat(days).hasSize(2);
        assertThat(days.get(0).getOrderNo()).isEqualTo(1);
        assertThat(days.get(1).getOrderNo()).isEqualTo(2);

        // 第 3 步：查 trip_item（按 dayId 批量）
        List<Long> dayIds = days.stream().map(TripDayEntity::getId).toList();
        List<TripItemEntity> items = tripItemRepository
                .findByDayIdInOrderByDayIdAscOrderNoAsc(dayIds);
        assertThat(items).hasSize(2);
        assertThat(items.get(0).getPoiNameSnapshot()).isEqualTo("陈家祠");
        assertThat(items.get(0).getBufferMin()).isEqualTo(10);
        assertThat(items.get(0).getFixedBooking()).isFalse();
    }

    @Test
    void findsNothingForUnknownId() {
        assertThat(tripRepository.findById(-1L)).isEmpty();
    }
}