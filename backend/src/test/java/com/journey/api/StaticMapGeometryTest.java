package com.journey.api;

import com.journey.application.StaticMapService;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 静态地图的坐标/缩放计算（阶段五 5.3）。
 *
 * <p>只测纯函数部分（{@code centerOf} / {@code zoomOf}）——
 * 取图与快照解析依赖 DB 与外部服务，放在 {@code StaticMapIT} 里。
 *
 * <p>为什么值得单独测：图幅与可视范围直接决定用户看到的地图是否「框住整个行程」，
 * 缩放算错的典型表现是「只看到一天的活动范围」。
 */
class StaticMapGeometryTest {

    @Test
    void centerOfSinglePointIsThatPoint() {
        double[] center = StaticMapService.centerOf(List.of(new double[]{113.25, 23.12}));

        assertThat(center[0]).isEqualTo(113.25);
        assertThat(center[1]).isEqualTo(23.12);
    }

    @Test
    void centerOfTwoPointsIsMidpoint() {
        double[] center = StaticMapService.centerOf(
                List.of(new double[]{113.0, 23.0}, new double[]{113.2, 23.2}));

        assertThat(center[0]).isCloseTo(113.1, org.assertj.core.data.Offset.offset(1e-9));
        assertThat(center[1]).isCloseTo(23.1, org.assertj.core.data.Offset.offset(1e-9));
    }

    @Test
    void zoomIsMaxForSinglePoint() {
        assertThat(StaticMapService.zoomOf(List.of(new double[]{113.25, 23.12})))
                .isEqualTo(14);
    }

    @Test
    void zoomDecreasesAsSpanGrows() {
        int tight = StaticMapService.zoomOf(
                List.of(new double[]{113.24, 23.12}, new double[]{113.26, 23.13}));
        int wide = StaticMapService.zoomOf(
                List.of(new double[]{113.0, 23.0}, new double[]{113.5, 23.5}));

        assertThat(wide)
                .as("跨度越大，zoom 必须越小（看得越远）")
                .isLessThan(tight);
    }

    @Test
    void zoomNeverGoesBelowFloor() {
        // 极端跨度（跨大半个中国）
        int zoom = StaticMapService.zoomOf(
                List.of(new double[]{100.0, 20.0}, new double[]{120.0, 40.0}));

        assertThat(zoom)
                .as("zoom 必须有下限，否则高德会拒绝请求")
                .isGreaterThanOrEqualTo(3);
    }

    @Test
    void mapSizeIsStable() {
        // 与 C 5.4 约定的画布：800×560（规划 2026-12-16 确认，不再写 750×400）
        // 改动必须同步通知前端
        assertThat(StaticMapService.MAP_WIDTH).isEqualTo(800);
        assertThat(StaticMapService.MAP_HEIGHT).isEqualTo(560);
    }
}