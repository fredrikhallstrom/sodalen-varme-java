package se.sodalen.heating.shadow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvFileSource;

@DisplayName("Skuggtjänsten")
class ShadowServiceTest {

    private static ShadowDataSource source(ShadowCycle... cycles) {
        Queue<ShadowCycle> queue = new ArrayDeque<>(List.of(cycles));
        return () -> {
            if (queue.isEmpty()) {
                return cycles[cycles.length - 1];
            }
            return queue.remove();
        };
    }

    @Test
    @DisplayName("Stegar inte om samma cykel hämtas flera gånger")
    void doesNotReplayADuplicateCycle() {
        ShadowCycle cycle = pythonCycle(
                1, 30.0, 56.1, 49.1, -18.0, 21.0, 30.0, 12.0,
                "heating", "Reglerar mot beräknad tilloppstemperatur",
                56.1, 18.0, 21.0, -18.0, 7.0, 10.0, 1.0, 0.9, 3.5);
        try (ShadowService service = new ShadowService(source(cycle, cycle))) {
            ShadowSnapshot first = service.pollOnce();
            ShadowSnapshot duplicate = service.pollOnce();

            assertEquals(first.cycleId(), duplicate.cycleId());
            assertEquals("stale", duplicate.status());
        }
    }

    @Nested
    @Tag("python")
    class SameAsPython {

        @ParameterizedTest
        @CsvFileSource(resources = "/shadow-cycle.csv", delimiter = ';', numLinesToSkip = 1)
        @DisplayName("Återspelar samma Pythoncykel med dess indata och tillstånd")
        void comparesTheSameCycle(
                String name,
                long cycleId,
                double dt,
                double flow,
                double ret,
                double outdoor,
                double indoor,
                double position,
                double hour,
                String mode,
                String reason,
                double flowSetpoint,
                double commandPosition,
                double indoorFused,
                double outdoorFiltered,
                double delta,
                double deltaExpected,
                double demand,
                double effectiveSlope,
                double effectiveKp) {
            ShadowCycle cycle = pythonCycle(cycleId, dt, flow, ret, outdoor, indoor, position, hour,
                    mode, reason, flowSetpoint, commandPosition, indoorFused, outdoorFiltered,
                    delta, deltaExpected, demand, effectiveSlope, effectiveKp);
            try (ShadowService service = new ShadowService(source(cycle))) {
                ShadowSnapshot snapshot = service.pollOnce();

                assertNotNull(snapshot, name);
                assertEquals(1, snapshot.schemaVersion(), name);
                assertEquals(cycleId, snapshot.cycleId(), name);
                assertEquals("fresh", snapshot.status(), name);
                assertEquals(reason, snapshot.reference().reason(), name);
                assertEquals(reason, snapshot.java().reason(), name);
                assertEquals(flow, snapshot.java().flow(), name);
                assertEquals(ret, snapshot.java().returns(), name);
                assertEquals(flowSetpoint, snapshot.reference().flowSetpoint(), name);
                assertEquals(flowSetpoint, snapshot.java().flowSetpoint(), name);
                assertEquals(0.0, snapshot.differences().get("flowSetpoint"), name);
                assertEquals(mode, snapshot.java().mode(), name);
                assertEquals(commandPosition, snapshot.java().position(), name);
                assertEquals(indoorFused, snapshot.java().indoor(), name);
                assertEquals(outdoorFiltered, snapshot.java().outdoor(), name);
                assertEquals(delta, snapshot.java().delta(), name);
                assertEquals(deltaExpected, snapshot.java().deltaExpected(), name);
                assertEquals(demand, snapshot.java().demand(), name);
                assertEquals(effectiveSlope, snapshot.java().effectiveSlope(), name);
                assertEquals(effectiveKp, snapshot.java().effectiveKp(), name);
            }
        }
    }

    private static ShadowCycle pythonCycle(
            long cycleId,
            double dt,
            double flow,
            double ret,
            double outdoor,
            double indoor,
            double position,
            double hour,
            String mode,
            String reason,
            double flowSetpoint,
            double commandPosition,
            double indoorFused,
            double outdoorFiltered,
            double delta,
            double deltaExpected,
            double demand,
            double effectiveSlope,
            double effectiveKp) {
        Map<String, Object> inputs = Map.of(
                "dt", dt,
                "flow", flow,
                "ret", ret,
                "outdoor", outdoor,
                "indoor", List.of(Map.of("key", "room", "temperature", indoor)),
                "position", position,
                "hour", hour);
        Map<String, Object> pythonOutput = Map.ofEntries(
                Map.entry("mode", mode),
                Map.entry("reason", reason),
                Map.entry("flow_setpoint", flowSetpoint),
                Map.entry("command_position", commandPosition),
                Map.entry("position", commandPosition),
                Map.entry("curve_flow", flowSetpoint),
                Map.entry("room_trim", 0.0),
                Map.entry("override_trim", 0.0),
                Map.entry("delta_trim", 0.0),
                Map.entry("indoor_fused", indoorFused),
                Map.entry("indoor_slow", indoorFused),
                Map.entry("outdoor_filtered", outdoorFiltered),
                Map.entry("delta", delta),
                Map.entry("delta_expected", deltaExpected),
                Map.entry("demand", demand),
                Map.entry("effective_slope", effectiveSlope),
                Map.entry("effective_kp", effectiveKp),
                Map.entry("heat_source", true),
                Map.entry("flags", List.of("delta_held_moving")),
                Map.entry("degraded", List.of()));
        return new ShadowCycle(
                1,
                "python-test-instance",
                cycleId,
                Instant.parse("2026-12-11T20:30:00Z"),
                Map.of("learn_enabled", false),
                inputs,
                Map.of(),
                pythonOutput);
    }
}
