package com.journey.api;

import com.journey.api.common.ApiResponse;
import com.journey.api.dto.HealthResp;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.Map;

@RestController
@RequestMapping("/api")
public class HealthController {

    private final String version;

    public HealthController(@Value("${app.version:0.1.0}") String version) {
        this.version = version;
    }

    @GetMapping("/health")
    public ApiResponse<HealthResp> health() {
        HealthResp data = new HealthResp(
                "UP",
                version,
                Instant.now(),
                Map.of("app", "UP")
        );
        return ApiResponse.ok(data);
    }
}
