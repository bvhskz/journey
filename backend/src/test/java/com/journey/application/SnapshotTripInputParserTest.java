package com.journey.application;

import com.journey.api.error.BizException;
import com.journey.domain.validation.model.DayPlan;
import com.journey.domain.validation.model.PlanItem;
import com.journey.domain.validation.model.TripInput;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDate;
import java.time.LocalTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link SnapshotTripInputParser} 单元测试。
 *
 * <p>重点覆盖容错口径：缺 origin / 空 tags / 时间两种格式 / 缺 durationMin 均不抛异常，
 * 只有快照本身损坏才抛 50001。
 */
class SnapshotTripInputParserTest {

    private SnapshotTripInputParser parser;

    @BeforeEach
    void setUp() {
        parser = new SnapshotTripInputParser(new ObjectMapper());
    }

    private static final String FULL = """
            {
              "tripId": 1,
              "pace": "STANDARD",
              "budgetMin": 100,
              "budgetMax": 300,
              "transportMode": "TRANSIT",
              "rulesetVersion": "1.0.0",
              "origin": {"name": "广州南站", "lng": 113.269, "lat": 23.005},
              "tags": ["博物馆", "历史街区"],
              "days": [
                {
                  "dayNo": 1,
                  "date": "2026-12-28",
                  "dayStartTime": "09:00",
                  "items": [
                    {"itemId": 10, "orderNo": 1, "amapPoiId": "B00140B59N", "poiName": "陈家祠",
                     "lng": 113.245448, "lat": 23.12715, "durationMin": 60,
                     "durationSource": "poi_category_rule@v1", "environment": "INDOOR",
                     "requestedStartTime": "09:30", "bufferMin": 10,
                     "fixedBooking": false, "mustVisit": true}
                  ]
                }
              ]
            }
            """;

    @Test
    void parsesBaselineSnapshot() {
        TripInput trip = parser.parse(FULL);

        assertThat(trip.tripId()).isEqualTo(1L);
        assertThat(trip.pace()).isEqualTo("STANDARD");
        assertThat(trip.budgetMin()).isEqualTo(100);
        assertThat(trip.budgetMax()).isEqualTo(300);
        assertThat(trip.transportMode()).isEqualTo("TRANSIT");
        assertThat(trip.tags()).containsExactly("博物馆", "历史街区");
        assertThat(trip.origin()).isNotNull();
        assertThat(trip.origin().name()).isEqualTo("广州南站");
        assertThat(trip.origin().lng()).isEqualTo(113.269);

        assertThat(trip.days()).hasSize(1);
        DayPlan day = trip.days().get(0);
        assertThat(day.dayNo()).isEqualTo(1);
        assertThat(day.date()).isEqualTo(LocalDate.of(2026, 12, 28));
        assertThat(day.dayStartTime()).isEqualTo(LocalTime.of(9, 0));

        assertThat(day.items()).hasSize(1);
        PlanItem item = day.items().get(0);
        assertThat(item.itemId()).isEqualTo(10L);
        assertThat(item.orderNo()).isEqualTo(1);
        assertThat(item.poiName()).isEqualTo("陈家祠");
        assertThat(item.amapPoiId()).isEqualTo("B00140B59N");
        assertThat(item.lng()).isEqualTo(113.245448);
        assertThat(item.durationMin()).isEqualTo(60);
        assertThat(item.environment()).isEqualTo("INDOOR");
        assertThat(item.requestedStartTime()).isEqualTo(LocalTime.of(9, 30));
        assertThat(item.bufferMin()).isEqualTo(10);
        assertThat(item.mustVisit()).isTrue();
    }

    @Test
    void handlesMissingOriginWithoutThrowing() {
        String json = FULL.replace(
                "\"origin\": {\"name\": \"广州南站\", \"lng\": 113.269, \"lat\": 23.005},",
                "");

        TripInput trip = parser.parse(json);

        assertThat(trip.origin()).isNull();
        assertThat(trip.days()).hasSize(1);
    }

    @Test
    void treatsEmptyOriginObjectAsNull() {
        String json = FULL.replace(
                "\"origin\": {\"name\": \"广州南站\", \"lng\": 113.269, \"lat\": 23.005},",
                "\"origin\": {},");

        assertThat(parser.parse(json).origin()).isNull();
    }

    @Test
    void handlesMissingTagsAsEmptyList() {
        String json = FULL.replace("\"tags\": [\"博物馆\", \"历史街区\"],", "");

        assertThat(parser.parse(json).tags()).isEmpty();
    }

    @Test
    void handlesEmptyDayWithoutItems() {
        String json = """
                {"tripId": 2, "days": [{"dayNo": 1, "date": "2026-12-28",
                 "dayStartTime": "09:00", "items": []}]}
                """;

        TripInput trip = parser.parse(json);

        assertThat(trip.days()).hasSize(1);
        assertThat(trip.days().get(0).items()).isEmpty();
    }

    @Test
    void acceptsBothTimeFormats() {
        String json = """
                {"tripId": 3, "days": [{"dayNo": 1, "dayStartTime": "09:00:00",
                 "items": [{"orderNo": 1, "poiName": "A", "requestedStartTime": "14:30:00"},
                           {"orderNo": 2, "poiName": "B", "requestedStartTime": "15:45"}]}]}
                """;

        DayPlan day = parser.parse(json).days().get(0);

        assertThat(day.dayStartTime()).isEqualTo(LocalTime.of(9, 0));
        assertThat(day.items().get(0).requestedStartTime()).isEqualTo(LocalTime.of(14, 30));
        assertThat(day.items().get(1).requestedStartTime()).isEqualTo(LocalTime.of(15, 45));
    }

    @Test
    void toleratesMissingDurationAndEnvironment() {
        String json = """
                {"tripId": 4, "days": [{"dayNo": 1, "dayStartTime": "09:00",
                 "items": [{"orderNo": 1, "poiName": "未知地点"}]}]}
                """;

        PlanItem item = parser.parse(json).days().get(0).items().get(0);

        assertThat(item.durationMin()).isNull();
        assertThat(item.environment()).isNull();
        assertThat(item.durationSource()).isNull();
    }

    @Test
    void rejectsBlankSnapshot() {
        assertThatThrownBy(() -> parser.parse("  "))
                .isInstanceOf(BizException.class);
    }

    @Test
    void rejectsMalformedJson() {
        assertThatThrownBy(() -> parser.parse("{not json"))
                .isInstanceOf(BizException.class);
    }

    @Test
    void toleratesInvalidTimeAsNull() {
        String json = """
                {"tripId": 5, "days": [{"dayNo": 1, "dayStartTime": "25:99",
                 "items": [{"orderNo": 1, "poiName": "A", "requestedStartTime": "bad"}]}]}
                """;

        DayPlan day = parser.parse(json).days().get(0);

        assertThat(day.dayStartTime()).isNull();
        assertThat(day.items().get(0).requestedStartTime()).isNull();
    }
}