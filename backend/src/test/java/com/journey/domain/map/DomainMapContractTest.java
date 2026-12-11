package com.journey.domain.map;

import com.journey.domain.enums.UnknownReason;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 阶段三 3.1 域接口口径：默认值、失败原因码与空值行为。
 */
class DomainMapContractTest {

    @Test
    void poiSearchQueryDefaultsToFirstPageAndTop3() {
        PoiSearchQuery query = new PoiSearchQuery("陈家祠", null, null, null, null, null, null);
        assertThat(query.page()).isEqualTo(1);
        assertThat(query.limit()).isEqualTo(3);
        assertThat(query.types()).isEmpty();
    }

    @Test
    void poiSearchQueryKeepsSearchScope() {
        PoiSearchQuery query = new PoiSearchQuery(
                "博物馆", "广州", List.of("140100"), new MapPoint(113.26, 23.13), 3000, 2, 5);
        assertThat(query.types()).containsExactly("140100");
        assertThat(query.center().lng()).isEqualTo(113.26);
        assertThat(query.radiusMeters()).isEqualTo(3000);
    }

    @Test
    void routeQueryDefaultsToTransit() {
        RouteQuery query = new RouteQuery(
                new MapPoint(113.1, 23.1), new MapPoint(113.2, 23.2), null, "广州");
        assertThat(query.transportMode()).isEqualTo("TRANSIT");
    }

    @Test
    void mapServiceExceptionCarriesUnknownReason() {
        MapServiceException ex = new MapServiceException(
                UnknownReason.AMAP_TIMEOUT, "search timeout");
        assertThat(ex.reason()).isEqualTo(UnknownReason.AMAP_TIMEOUT);
        assertThatThrownBy(() -> new MapServiceException(null, "x"))
                .isInstanceOf(NullPointerException.class);
    }
}
