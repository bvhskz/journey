package com.journey.domain.validation.util;

import java.time.LocalTime;

/**
 * 分钟与时间文本工具。
 *
 * <p>调度内部统一用「零点起的分钟数」计算，避免 {@link LocalTime} 在跨 24:00 时回绕；
 * 证据输出同样使用分钟推导的 {@code HH:mm}（允许 24:xx / 25:xx）。
 */
public final class TimeUtil {

    private TimeUtil() {
    }

    public static int minutesOf(LocalTime time) {
        return time == null ? 0 : time.getHour() * 60 + time.getMinute();
    }

    public static LocalTime toLocalTime(int minuteOfDay) {
        int normalized = Math.floorMod(minuteOfDay, 24 * 60);
        return LocalTime.of(normalized / 60, normalized % 60);
    }

    public static String formatHm(int minuteOfDay) {
        return String.format("%02d:%02d", minuteOfDay / 60, minuteOfDay % 60);
    }

    public static String formatHm(LocalTime time) {
        return time == null ? null : formatHm(minutesOf(time));
    }
}
