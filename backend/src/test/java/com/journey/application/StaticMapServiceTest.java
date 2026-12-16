package com.journey.application;

import com.journey.domain.map.MapPoint;
import com.journey.infra.entity.ValidationRunEntity;
import com.journey.infra.map.AmapMapAdapter;
import com.journey.infra.repository.ValidationRunRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * static-map 成功路径 / 7 参重载调用（阶段五 5.3 三次复审返修）。
 *
 * <p>验证：直接调用 B 的 7 参 {@code staticMapPng(... List<MapPoint>, boolean)}，
 * 宽高 800×560、markers 顺序与 report_snapshot 当天 items 顺序一致、drawPath=true。
 */
class StaticMapServiceTest {

    private static final String SNAPSHOT = """
            {"days":[
              {"dayNo":1,"items":[
                {"orderNo":2,"lng":113.30,"lat":23.12},
                {"orderNo":1,"lng":113.25,"lat":23.13}
              ]},
              {"dayNo":2,"items":[{"orderNo":1,"lng":113.4,"lat":23.2}]}
            ]}
            """;

    private static ObjectProvider<AmapMapAdapter> providerOf(AmapMapAdapter adapter) {
        return new ObjectProvider<>() {
            @Override
            public AmapMapAdapter getObject(Object... args) {
                return adapter;
            }

            @Override
            public AmapMapAdapter getIfAvailable() {
                return adapter;
            }

            @Override
            public AmapMapAdapter getIfUnique() {
                return adapter;
            }
        };
    }

    private static ValidationRunEntity runWithSnapshot(String snapshot) {
        ValidationRunEntity run = new ValidationRunEntity(
                1L, 10L, "1.0.0", "hash", "{}", LocalDateTime.of(2026, 12, 16, 9, 0));
        run.setReportSnapshot(snapshot);
        return run;
    }

    @Test
    @SuppressWarnings("unchecked")
    void renderPngCallsSevenArgOverloadWithMarkersInItemOrder() {
        ValidationRunRepository repo = mock(ValidationRunRepository.class);
        AmapMapAdapter adapter = mock(AmapMapAdapter.class);
        byte[] png = new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47};
        when(repo.findFirstByTripIdOrderByIdDesc(1L))
                .thenReturn(Optional.of(runWithSnapshot(SNAPSHOT)));
        when(adapter.staticMapPng(anyDouble(), anyDouble(), anyInt(),
                eq(800), eq(560), anyList(), eq(true))).thenReturn(png);

        StaticMapService service = new StaticMapService(repo, providerOf(adapter), new ObjectMapper());
        byte[] result = service.renderPng(1L, null, 1);

        assertThat(result).isEqualTo(png);
        ArgumentCaptor<List<MapPoint>> markers = ArgumentCaptor.forClass(List.class);
        verify(adapter).staticMapPng(anyDouble(), anyDouble(), anyInt(),
                eq(800), eq(560), markers.capture(), eq(true));
        assertThat(markers.getValue()).containsExactly(
                new MapPoint(113.30, 23.12),
                new MapPoint(113.25, 23.13));
    }

    @Test
    @SuppressWarnings("unchecked")
    void singlePointStillCallsSevenArgWithDrawPathTrue() {
        ValidationRunRepository repo = mock(ValidationRunRepository.class);
        AmapMapAdapter adapter = mock(AmapMapAdapter.class);
        byte[] png = new byte[]{1, 2, 3};
        when(repo.findFirstByTripIdOrderByIdDesc(1L))
                .thenReturn(Optional.of(runWithSnapshot(SNAPSHOT)));
        when(adapter.staticMapPng(anyDouble(), anyDouble(), anyInt(),
                eq(800), eq(560), anyList(), eq(true))).thenReturn(png);

        StaticMapService service = new StaticMapService(repo, providerOf(adapter), new ObjectMapper());
        assertThat(service.renderPng(1L, null, 2)).isEqualTo(png);

        ArgumentCaptor<List<MapPoint>> markers = ArgumentCaptor.forClass(List.class);
        verify(adapter).staticMapPng(anyDouble(), anyDouble(), anyInt(),
                eq(800), eq(560), markers.capture(), eq(true));
        assertThat(markers.getValue()).containsExactly(new MapPoint(113.4, 23.2));
    }
}
