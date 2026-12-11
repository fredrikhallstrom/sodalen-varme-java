package se.sodalen.heating.shadow;

import java.time.Instant;
import java.util.Map;

public record ShadowCycle(
        int schemaVersion,
        String sourceInstanceId,
        long cycleId,
        Instant sampledAt,
        Map<String, Object> tuning,
        Map<String, Object> inputs,
        Map<String, Object> stateBefore,
        Map<String, Object> pythonOutput) {
}
