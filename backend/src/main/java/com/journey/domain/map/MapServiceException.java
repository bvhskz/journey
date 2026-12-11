package com.journey.domain.map;

import com.journey.domain.enums.UnknownReason;

import java.util.Objects;

/**
 * 地图类外部调用失败，携带 unknown 原因码。
 *
 * <p>规则层捕获后产出 {@code level=UNKNOWN} 的 finding，并把
 * {@link #reason()} 写入 {@code evidence.unknownReason}；不得吞掉异常按 PASS 处理。
 */
public class MapServiceException extends RuntimeException {

    private final UnknownReason reason;

    public MapServiceException(UnknownReason reason, String message) {
        super(message);
        this.reason = Objects.requireNonNull(reason, "reason");
    }

    public MapServiceException(UnknownReason reason, String message, Throwable cause) {
        super(message, cause);
        this.reason = Objects.requireNonNull(reason, "reason");
    }

    public UnknownReason reason() {
        return reason;
    }
}
