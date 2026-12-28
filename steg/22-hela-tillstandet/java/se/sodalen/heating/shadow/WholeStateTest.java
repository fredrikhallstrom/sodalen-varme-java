package se.sodalen.heating.shadow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class WholeStateTest {

    /** One cycle, and which parts of the state and the inputs its answer depends on. */
    record Case(ShadowCycle cycle, String shows) {
        @Override
        public String toString() {
            return cycle.sourceInstanceId() + " cykel " + cycle.cycleId() + ", beror på " + shows;
        }
    }

    static List<Case> cycles() throws IOException {
        ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());
        List<Case> cases = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                WholeStateTest.class.getResourceAsStream("/cycles.jsonl"), StandardCharsets.UTF_8))) {
            for (String line = reader.readLine(); line != null; line = reader.readLine()) {
                ObjectNode tree = (ObjectNode) mapper.readTree(line);
                List<String> shows = new ArrayList<>();
                for (JsonNode part : tree.remove("shows")) {
                    shows.add(part.asText());
                }
                cases.add(new Case(mapper.treeToValue(tree, ShadowCycle.class), String.join(" ", shows)));
            }
        }
        return cases;
    }

    @Nested
    @Tag("python")
    class SameAsPython {

        @ParameterizedTest
        @MethodSource("se.sodalen.heating.shadow.WholeStateTest#cycles")
        void answersTheWholeCycle(Case one) {
            ShadowCycle cycle = one.cycle();
            try (ShadowService service = new ShadowService(() -> cycle, Clock.fixed(cycle.sampledAt(), ZoneOffset.UTC))) {
                ShadowSnapshot snapshot = service.pollOnce();

                assertNotNull(snapshot, "pollOnce svarade null");
                assertNull(snapshot.error());
                assertEquals("fresh", snapshot.status());
                ShadowValues python = snapshot.reference();
                ShadowValues java = snapshot.java();
                assertEquals(python.mode(), java.mode(), "mode");
                assertEquals(python.reason(), java.reason(), "reason");
                assertEquals(python.flags(), java.flags(), "flags");
                assertEquals(python.degraded(), java.degraded(), "degraded");
                assertEquals(python.heatSource(), java.heatSource(), "heatSource");
                same(python.indoor(), java.indoor(), "indoor");
                same(python.outdoor(), java.outdoor(), "outdoor");
                same(python.flowSetpoint(), java.flowSetpoint(), "flowSetpoint");
                same(python.position(), java.position(), "position");
                same(python.curveFlow(), java.curveFlow(), "curveFlow");
                same(python.roomTrim(), java.roomTrim(), "roomTrim");
                same(python.overrideTrim(), java.overrideTrim(), "overrideTrim");
                same(python.deltaTrim(), java.deltaTrim(), "deltaTrim");
                same(python.delta(), java.delta(), "delta");
                same(python.deltaExpected(), java.deltaExpected(), "deltaExpected");
                same(python.demand(), java.demand(), "demand");
                same(python.effectiveSlope(), java.effectiveSlope(), "effectiveSlope");
                same(python.effectiveKp(), java.effectiveKp(), "effectiveKp");
                for (Map.Entry<String, Double> difference : snapshot.differences().entrySet()) {
                    assertTrue(Math.abs(difference.getValue()) < 1e-6, "skillnaden i " + difference);
                }
            }
        }

        private static void same(Double python, Double java, String field) {
            if (python == null || java == null) {
                assertEquals(python, java, field);
            } else {
                assertEquals(python, java, 1e-6, field);
            }
        }
    }
}
