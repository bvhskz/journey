package com.journey.api.dto;

import java.time.Instant;
import java.util.Map;

public record HealthResp(
        String status,
        String version,
        Instant timestamp,
        Map<String, String> components
) {
}
