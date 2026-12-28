package se.sodalen.heating.shadow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvFileSource;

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

    static final Instant SAMPLED = Instant.parse("2026-12-11T20:30:00Z");

    /** A clock the test moves by hand. */
    private static final class TestClock extends Clock {
        private Instant now = SAMPLED;

        TestClock at(long secondsAfterSample) {
            now = SAMPLED.plusSeconds(secondsAfterSample);
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }

    private static ShadowCycle designCycle(long cycleId) {
        return pythonCycle(
                cycleId, 30.0, 56.1, 49.1, -18.0, 21.0, 30.0, 12.0,
                "heating", "Reglerar mot beräknad tilloppstemperatur",
                56.1, 18.0, 21.0, -18.0, 7.0, 10.0, 1.0, 0.9, 3.5);
    }

    private static ShadowCycle changed(ShadowCycle cycle, int schemaVersion, String instance,
                                       Map<String, Object> stateBefore, Map<String, Object> pythonOutput) {
        return new ShadowCycle(schemaVersion, instance, cycle.cycleId(), cycle.sampledAt(), cycle.tuning(),
                cycle.inputs(), stateBefore, pythonOutput);
    }

    @Nested
    class TheComparison {

        @Test
        void differencesAreJavaMinusReference() {
            ShadowCycle cycle = designCycle(1);
            Map<String, Object> output = new HashMap<>(cycle.pythonOutput());
            output.put("flow_setpoint", 50.0);
            output.put("delta", null);
            try (ShadowService service = new ShadowService(
                    source(changed(cycle, 1, "python-test-instance", Map.of(), output)), new TestClock())) {
                ShadowSnapshot snapshot = service.pollOnce();

                assertNotNull(snapshot, "pollOnce svarade null");
                assertEquals(50.0, snapshot.reference().flowSetpoint());
                assertEquals(6.1, snapshot.differences().get("flowSetpoint"), 1e-9);
                assertNull(snapshot.reference().delta());
                assertNull(snapshot.differences().get("delta"), "ingen skillnad mot ett saknat värde");
            }
        }

        @Test
        void restoresTheTuningAndTheLearnedState() {
            ShadowCycle cycle = designCycle(1);
            ShadowCycle taught = new ShadowCycle(1, cycle.sourceInstanceId(), 1, cycle.sampledAt(),
                    Map.of("learn_enabled", false, "curve_slope", 1.1), cycle.inputs(),
                    Map.of("learned", Map.of("slope_trim", 0.1)), cycle.pythonOutput());
            try (ShadowService service = new ShadowService(source(taught), new TestClock())) {
                ShadowSnapshot snapshot = service.pollOnce();

                assertNotNull(snapshot, "pollOnce svarade null");
                assertEquals(1.2, snapshot.java().effectiveSlope(), 1e-9, "1,1 från installatören och 0,1 lärt");
                assertEquals(0.3, snapshot.differences().get("effectiveSlope"), 1e-9);
            }
        }
    }

    @Nested
    class TheSameCycle {

        @Test
        void doesNotReplayADuplicateCycle() {
            ShadowCycle cycle = designCycle(1);
            try (ShadowService service = new ShadowService(source(cycle, cycle), new TestClock().at(5))) {
                ShadowSnapshot first = service.pollOnce();
                ShadowSnapshot duplicate = service.pollOnce();

                assertNotNull(first, "pollOnce svarade null");
                assertEquals("fresh", first.status());
                assertEquals(first.cycleId(), duplicate.cycleId());
                assertEquals("fresh", duplicate.status(), "en cykel tar 30 sekunder och hämtas var femte");
                assertSame(first.java(), duplicate.java(), "samma uträkning, inte en ny");
            }
        }

        @Test
        void replaysANewCycleOrANewInstance() {
            ShadowCycle first = designCycle(1);
            ShadowCycle second = designCycle(2);
            ShadowCycle restarted = changed(second, 1, "efter-omstart", Map.of(), second.pythonOutput());
            try (ShadowService service = new ShadowService(source(first, second, restarted),
                    new TestClock())) {
                ShadowSnapshot one = service.pollOnce();
                assertNotNull(one, "pollOnce svarade null");
                assertEquals(2, service.pollOnce().cycleId());
                ShadowSnapshot three = service.pollOnce();
                assertEquals(2, three.cycleId());
                assertEquals("efter-omstart", three.sourceInstanceId());
            }
        }
    }

    @Nested
    class TheStatus {

        @Test
        void becomesStaleAfterNinetySeconds() {
            TestClock clock = new TestClock();
            try (ShadowService service = new ShadowService(source(designCycle(1)), clock)) {
                clock.at(90);
                assertNotNull(service.pollOnce(), "pollOnce svarade null");
                assertEquals("fresh", service.latest().status());

                clock.at(91);
                assertEquals("stale", service.pollOnce().status(), "samma cykel, men HA har tystnat");
                assertEquals("stale", service.latest().status());
            }
        }

        @Test
        void keepsTheLastValuesWhenTheSourceFails() {
            Queue<ShadowCycle> queue = new ArrayDeque<>(List.of(designCycle(7)));
            ShadowDataSource source = () -> {
                if (queue.isEmpty()) {
                    throw new IOException("HA svarar inte");
                }
                return queue.remove();
            };
            try (ShadowService service = new ShadowService(source, new TestClock())) {
                ShadowSnapshot first = service.pollOnce();
                assertNotNull(first, "pollOnce svarade null");
                assertNull(first.error());

                ShadowSnapshot failed = service.pollOnce();

                assertEquals("unavailable", failed.status());
                assertEquals("HA svarar inte", failed.error());
                assertEquals(7, failed.cycleId());
                assertEquals(first.java(), failed.java());
                assertEquals("unavailable", service.latest().status());
            }
        }

        @Test
        void refusesAnUnknownSchema() {
            ShadowCycle cycle = designCycle(1);
            try (ShadowService service = new ShadowService(
                    source(changed(cycle, 2, "python-test-instance", Map.of(), cycle.pythonOutput())),
                    new TestClock())) {
                ShadowSnapshot snapshot = service.pollOnce();

                assertNotNull(snapshot, "pollOnce svarade null");
                assertEquals("error", snapshot.status());
                assertNotNull(snapshot.error());
                assertNull(snapshot.java());
            }
        }
    }

    @Nested
    class TheListeners {

        @Test
        void tellsTheListener() {
            List<ShadowSnapshot> heard = new ArrayList<>();
            try (ShadowService service = new ShadowService(source(designCycle(1)), new TestClock())) {
                assertNull(service.latest(), "ingen cykel än");
                service.addListener(heard::add);

                service.pollOnce();

                assertEquals(1, heard.size());
                assertSame(service.latest(), heard.getFirst());
            }
        }

        @Test
        void startPollsAtOnce() throws Exception {
            BlockingQueue<ShadowSnapshot> heard = new LinkedBlockingQueue<>();
            try (ShadowService service = new ShadowService(source(designCycle(1)), new TestClock())) {
                service.addListener(heard::add);

                service.start();

                assertNotNull(heard.poll(3, TimeUnit.SECONDS), "den första cykeln hämtas direkt, inte efter fem sekunder");
            }
        }
    }

    @Nested
    @Tag("python")
    class SameAsPython {

        @ParameterizedTest
        @CsvFileSource(resources = "/shadow-cycle.csv", delimiter = ';', numLinesToSkip = 1)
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
            try (ShadowService service = new ShadowService(source(cycle), new TestClock())) {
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
                SAMPLED,
                Map.of("learn_enabled", false),
                inputs,
                Map.of(),
                pythonOutput);
    }
}
