package com.journey.domain.validation.analysis;

import com.journey.domain.validation.util.GeoUtil;

import java.util.List;

/**
 * 绕行指数分析：actual / best，固定首点的开放路径 2-opt 优化。
 *
 * <p>actual 为当天相邻点直线距离之和（n−1 条边，回程不计）；best 为固定首点的
 * 2-opt 局部搜索结果。分子分母同口径，指数恒 ≥ 1（浮点误差按 1.0 兜底）。
 * 距离使用 haversine，措辞为「直线距离之和」，不代表实际道路长度。
 */
public final class DetourIndexAnalyzer {

    private static final double EPS = 1e-9;

    public DetourResult analyze(List<GeoPoint> points) {
        int n = points == null ? 0 : points.size();
        if (n < 2) {
            return new DetourResult(0, 0, 1.0);
        }
        double actual = openPathLength(points, identityOrder(n));
        int[] order = optimizedOrder(points);
        double best = openPathLength(points, order);
        double index = best <= EPS ? 1.0 : actual / best;
        if (index < 1.0) {
            index = 1.0;
        }
        return new DetourResult(actual, best, index);
    }

    public record DetourResult(double actual, double best, double index) {
    }

    private static int[] optimizedOrder(List<GeoPoint> points) {
        int n = points.size();
        int[] order = identityOrder(n);
        double best = openPathLength(points, order);
        boolean improved = true;
        while (improved) {
            improved = false;
            for (int i = 1; i < n - 1; i++) {
                for (int j = i + 1; j < n; j++) {
                    reverse(order, i, j);
                    double candidate = openPathLength(points, order);
                    if (candidate + EPS < best) {
                        best = candidate;
                        improved = true;
                    } else {
                        reverse(order, i, j);
                    }
                }
            }
        }
        return order;
    }

    private static int[] identityOrder(int n) {
        int[] order = new int[n];
        for (int i = 0; i < n; i++) {
            order[i] = i;
        }
        return order;
    }

    private static double openPathLength(List<GeoPoint> points, int[] order) {
        double length = 0;
        for (int i = 0; i < order.length - 1; i++) {
            GeoPoint a = points.get(order[i]);
            GeoPoint b = points.get(order[i + 1]);
            length += GeoUtil.haversine(a.lng(), a.lat(), b.lng(), b.lat());
        }
        return length;
    }

    private static void reverse(int[] order, int from, int to) {
        while (from < to) {
            int tmp = order[from];
            order[from] = order[to];
            order[to] = tmp;
            from++;
            to--;
        }
    }
}
