package com.journey.domain.validation.util;

/**
 * 名称相似度（Jaro-Winkler），R1.1 存在性判定使用。
 *
 * <p>口径（与 B 的 3.2 归一化样本一致）：
 * <ul>
 *   <li>先经 {@link NameUtil#normalize} 归一化（全角空格→半角、压缩空白、小写）</li>
 *   <li>Jaro 匹配窗口 = {@code max(lenA, lenB) / 2 - 1}</li>
 *   <li>Winkler 前缀最长 4，缩放系数 0.1，boost 阈值 0（Jaro &gt; 0 即加成）</li>
 * </ul>
 * 纯函数、无状态，同一输入必定同一结果。
 */
public final class SimilarityMatcher {

    private static final int MAX_PREFIX = 4;
    private static final double PREFIX_SCALING = 0.1;

    private SimilarityMatcher() {
    }

    /** 归一化后的 Jaro-Winkler 相似度，范围 0–1；任一为空返回 0。 */
    public static double similarity(String left, String right) {
        String a = NameUtil.normalize(left);
        String b = NameUtil.normalize(right);
        if (a.isEmpty() || b.isEmpty()) {
            return 0.0;
        }
        if (a.equals(b)) {
            return 1.0;
        }
        double jaro = jaro(a, b);
        if (jaro <= 0.0) {
            return 0.0;
        }
        int prefix = 0;
        int maxPrefix = Math.min(MAX_PREFIX, Math.min(a.length(), b.length()));
        while (prefix < maxPrefix && a.charAt(prefix) == b.charAt(prefix)) {
            prefix++;
        }
        return jaro + prefix * PREFIX_SCALING * (1.0 - jaro);
    }

    static double jaro(String a, String b) {
        int lenA = a.length();
        int lenB = b.length();
        int window = Math.max(0, Math.max(lenA, lenB) / 2 - 1);

        boolean[] matchedA = new boolean[lenA];
        boolean[] matchedB = new boolean[lenB];
        int matches = 0;

        for (int i = 0; i < lenA; i++) {
            int from = Math.max(0, i - window);
            int to = Math.min(i + window + 1, lenB);
            for (int j = from; j < to; j++) {
                if (!matchedB[j] && a.charAt(i) == b.charAt(j)) {
                    matchedA[i] = true;
                    matchedB[j] = true;
                    matches++;
                    break;
                }
            }
        }
        if (matches == 0) {
            return 0.0;
        }

        int transpositions = 0;
        int k = 0;
        for (int i = 0; i < lenA; i++) {
            if (!matchedA[i]) {
                continue;
            }
            while (!matchedB[k]) {
                k++;
            }
            if (a.charAt(i) != b.charAt(k)) {
                transpositions++;
            }
            k++;
        }

        double m = matches;
        return (m / lenA + m / lenB + (m - transpositions / 2.0) / m) / 3.0;
    }
}
