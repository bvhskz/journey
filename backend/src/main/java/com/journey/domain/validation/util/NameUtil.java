package com.journey.domain.validation.util;

import java.util.Locale;

/**
 * 名称/标签规范化：全角空格转半角、压缩空白、去首尾空白、转小写。
 *
 * <p>R4.1 的标签匹配与 R3.2 的无 POI ID 折返识别均使用同一口径，保证结果可复现。
 */
public final class NameUtil {

    private NameUtil() {
    }

    public static String normalize(String value) {
        if (value == null) {
            return "";
        }
        String normalized = value.replace('　', ' ').trim();
        normalized = normalized.replaceAll("\\s+", " ");
        return normalized.toLowerCase(Locale.ROOT);
    }
}
