package se.sodalen.heating.shadow;

import java.time.Instant;
import java.util.Map;

public record ShadowSnapshot(
        int schemaVersion,
        String sourceInstanceId,
        long cycleId,
        Instant sampledAt,
        String status,
        ShadowValues reference,
        ShadowValues java,
        Map<String, Double> differences,
        String error) {
}
