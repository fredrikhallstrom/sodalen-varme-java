package se.sodalen.heating.shadow;

import java.util.List;

public record ShadowValues(
        String mode,
        String reason,
        Double indoor,
        Double outdoor,
        Double flow,
        Double returns,
        Double flowSetpoint,
        Double position,
        Double curveFlow,
        Double roomTrim,
        Double overrideTrim,
        Double deltaTrim,
        Double delta,
        Double deltaExpected,
        Double demand,
        Double effectiveSlope,
        Double effectiveKp,
        Boolean heatSource,
        List<String> flags,
        List<String> degraded) {
}
