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

    private int[] optimizedOrder(List<GeoPoint> points) {
        return optimizedOrder(points, java.util.Set.of(0));
    }

    /**
     * 固定指定位置的 2-opt 开放路径优化。
     *
     * <p>位置 0（首点）始终锁定；{@code lockedPositions} 中位于 {@code [0, n)} 的下标
     * 也保持原位不动。仅在锁定位之间的连续未锁定区间内翻转，因此固定预约项与首点
     * 不会移动，但会作为路径连接的锚点参与总长度评估。返回的 {@code order[p]}
     * 表示新顺序中第 {@code p} 位来自原列表的下标。
     */
    public int[] optimizedOrder(List<GeoPoint> points, java.util.Set<Integer> lockedPositions) {
        int n = points.size();
        int[] order = identityOrder(n);
        java.util.Set<Integer> locked = new java.util.HashSet<>();
        locked.add(0);
        if (lockedPositions != null) {
            for (Integer position : lockedPositions) {
                if (position != null && position >= 0 && position < n) {
                    locked.add(position);
                }
            }
        }
        int start = 0;
        while (start < n) {
            if (locked.contains(start)) {
                start++;
                continue;
            }
            int end = start;
            while (end + 1 < n && !locked.contains(end + 1)) {
                end++;
            }
            double best = openPathLength(points, order);
            boolean improved = true;
            while (improved) {
                improved = false;
                for (int i = start; i < end; i++) {
                    for (int j = i + 1; j <= end; j++) {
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
            start = end + 1;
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
