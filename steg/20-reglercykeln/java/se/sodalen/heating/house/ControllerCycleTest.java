package se.sodalen.heating.house;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static se.sodalen.heating.house.Stored.assertClose;
import static se.sodalen.heating.house.Stored.assertSameDict;
import static se.sodalen.heating.house.Stored.bool;
import static se.sodalen.heating.house.Stored.dict;
import static se.sodalen.heating.house.Stored.nullableBool;
import static se.sodalen.heating.house.Stored.number;
import static se.sodalen.heating.house.Stored.required;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvFileSource;

@DisplayName("Regulatorns hela cykel")
class ControllerCycleTest {

    static HeatingController made(Tuning tuning, LearnedState state) {
        return new HeatingController(tuning, state, null, null, null, null);
    }

    static ControlInputs inputs(String cell) {
        Map<String, Object> values = dict(cell);
        ControlInputs input = new ControlInputs(asDouble(values.get("dt")));
        input.flow = optionalDouble(values.get("flow"));
        input.ret = optionalDouble(values.get("ret"));
        input.outdoor = optionalDouble(values.get("outdoor"));
        if (values.containsKey("indoor") && values.get("indoor") != null) {
            input.indoor.add(new SensorReading("rum", optionalDouble(values.get("indoor"))));
        }
        input.position = optionalDouble(values.get("position"));
        input.hour = optionalDouble(values.get("hour"));
        input.wind = optionalDouble(values.get("wind"));
        input.windBearing = optionalDouble(values.get("wind_bearing"));
        input.sunElevation = optionalDouble(values.get("sun_elevation"));
        input.cloud = optionalDouble(values.get("cloud"));
        input.sunlight = optionalDouble(values.get("sunlight"));
        input.boiler = optionalDouble(values.get("boiler"));
        input.boilerLimit = optionalDouble(values.get("boiler_limit"));
        input.sinceFailsafe = optionalDouble(values.get("since_failsafe"));
        if (values.containsKey("override_active")) {
            input.overrideActive = (Boolean) values.get("override_active");
        }
        if (values.containsKey("target_changed")) {
            input.targetChanged = (Boolean) values.get("target_changed");
        }
        if (values.containsKey("heating_enabled")) {
            input.heatingEnabled = (Boolean) values.get("heating_enabled");
        }
        if (values.containsKey("hot_water")) {
            input.hotWater = (Boolean) values.get("hot_water");
        }
        if (values.containsKey("boiler_failing")) {
            input.boilerFailing = (Boolean) values.get("boiler_failing");
        }
        if (values.containsKey("sweeping")) {
            input.sweeping = (Boolean) values.get("sweeping");
        }
        if (values.containsKey("emergency")) {
            input.emergency = (String) values.get("emergency");
        }
        return input;
    }

    static Double optionalDouble(Object value) {
        return value == null ? null : ((Number) value).doubleValue();
    }

    static double asDouble(Object value) {
        return ((Number) value).doubleValue();
    }

    static String text(String value) {
        return value == null ? "" : value;
    }

    static Map<String, Object> stateFields(LearnedState state) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("integral", state.integral);
        fields.put("last_flow", state.lastFlow);
        fields.put("position", state.position);
        fields.put("needs_reseed", state.needsReseed);
        fields.put("seconds_without_flow", state.secondsWithoutFlow);
        fields.put("seconds_stopped", state.secondsStopped);
        fields.put("seconds_since_stop", state.secondsSinceStop);
        fields.put("seconds_steady", state.secondsSteady);
        fields.put("seconds_warm", state.secondsWarm);
        fields.put("last_flow_setpoint", state.lastFlowSetpoint);
        fields.put("coasting", state.coasting);
        fields.put("recovering", state.recovering);
        fields.put("boiler_overheated", state.boilerOverheated);
        fields.put("process_gain", state.processGain);
        fields.put("balance_shift", state.balanceShift);
        fields.put("slope_trim", state.slopeTrim);
        return fields;
    }

    static void sameLearning(ControlOutput out, String expected, String name) {
        String[] entries = expected == null || expected.isEmpty()
                ? new String[0] : expected.split("\\|", -1);
        assertEquals(entries.length, out.learning.size(), name + ": learner count");
        for (String entry : entries) {
            String[] fields = entry.split(",", -1);
            LearnerStatus actual = out.learning.get(fields[0]);
            assertTrue(actual != null, name + ": missing learner " + fields[0]);
            assertEquals(bool(fields[1]), actual.learning(), name + ": " + fields[0] + " learning");
            assertEquals(fields[2], actual.why(), name + ": " + fields[0] + " why");
            assertClose(number(fields[3]), actual.number(), name + ": " + fields[0] + " value");
        }
    }

    static void sameOutput(ControlOutput out, String mode, String reason, String flowSetpoint,
                           String commandPosition, String position, String failsafeFlow, String flowError,
                           String curveFlow, String roomTrim, String overrideTrim, String deltaTrim,
                           String indoorFused, String indoorSlow, String outdoorFiltered, String curveOutdoor,
                           String outdoorSummer, String delta, String deltaExpected, String demand,
                           String effectiveSlope, String effectiveKp, String heatSource, String coldBoilerCap,
                           String flags, String degraded, String learning, String name) {
        assertEquals(mode, out.mode, name + ": mode");
        assertEquals(reason, out.reason, name + ": reason");
        assertClose(number(flowSetpoint), out.flowSetpoint, name + ": flow setpoint");
        assertClose(number(commandPosition), out.commandPosition, name + ": command position");
        assertClose(number(position), out.position, name + ": position");
        assertClose(number(failsafeFlow), out.failsafeFlow, name + ": failsafe flow");
        assertClose(number(flowError), out.flowError, name + ": flow error");
        assertClose(number(curveFlow), out.curveFlow, name + ": curve flow");
        assertClose(number(roomTrim), out.roomTrim, name + ": room trim");
        assertClose(number(overrideTrim), out.overrideTrim, name + ": override trim");
        assertClose(number(deltaTrim), out.deltaTrim, name + ": delta trim");
        assertClose(number(indoorFused), out.indoorFused, name + ": indoor fused");
        assertClose(number(indoorSlow), out.indoorSlow, name + ": indoor slow");
        assertClose(number(outdoorFiltered), out.outdoorFiltered, name + ": outdoor filtered");
        assertClose(number(curveOutdoor), out.curveOutdoor, name + ": curve outdoor");
        assertClose(number(outdoorSummer), out.outdoorSummer, name + ": outdoor summer");
        assertClose(number(delta), out.delta, name + ": delta");
        assertClose(number(deltaExpected), out.deltaExpected, name + ": expected delta");
        assertClose(required(demand), out.demand, name + ": demand");
        assertClose(required(effectiveSlope), out.effectiveSlope, name + ": effective slope");
        assertClose(required(effectiveKp), out.effectiveKp, name + ": effective Kp");
        if (heatSource == null) {
            assertNull(out.heatSource, name + ": heat source");
        } else {
            assertEquals(nullableBool(heatSource), out.heatSource, name + ": heat source");
        }
        assertClose(number(coldBoilerCap), out.coldBoilerCap, name + ": cold boiler cap");
        assertEquals(text(flags).isEmpty() ? List.of() : List.of(flags.split("\\|", -1)),
                out.flags, name + ": flags");
        assertEquals(text(degraded).isEmpty() ? List.of() : List.of(degraded.split("\\|", -1)),
                out.degraded, name + ": degraded");
        sameLearning(out, learning, name);
    }

    @Nested
    class TheWholeCycle {

        @Test
        @DisplayName("Ger dimensionerande tillopp vid dimensionerande kyla")
        void givesDesignSupplyAtDesignOutdoor() {
            Tuning tuning = new Tuning();
            tuning.learnEnabled = false;
            HeatingController loop = made(tuning, new LearnedState());
            ControlInputs input = new ControlInputs(30.0);
            input.outdoor = -18.0;
            input.flow = 56.1;
            input.ret = 49.1;
            input.indoor.add(new SensorReading("rum", 21.0));

            ControlOutput out = loop.step(input);

            assertClose(56.1, out.curveFlow, "design supply");
        }

        @Test
        @DisplayName("Stänger ventilen när värmningen är avstängd")
        void closesValveWhenHeatingIsDisabled() {
            Tuning tuning = new Tuning();
            tuning.learnEnabled = false;
            HeatingController loop = made(tuning, new LearnedState());
            ControlInputs input = new ControlInputs(30.0);
            input.heatingEnabled = false;
            input.outdoor = -5.0;
            input.flow = 45.0;
            input.ret = 38.0;
            input.indoor.add(new SensorReading("rum", 21.0));

            ControlOutput out = loop.step(input);

            assertEquals(Model.MODE_OFF, out.mode);
            assertEquals(0.0, out.commandPosition);
            assertNull(out.flowSetpoint);
        }

        @Test
        @DisplayName("Halva komfortbandet under målet ger halva påslaget efter en nedsänkning")
        void recoveryGainFollowsTheDistanceToTheTarget() {
            Tuning tuning = new Tuning();
            tuning.learnEnabled = false;
            tuning.roomGain = 3.0;
            tuning.coastComfortBand = 2.0;
            tuning.coastRecoveryGain = 2.0;
            LearnedState state = new LearnedState();
            state.recovering = true;

            ControlOutput out = made(tuning, state).step(room(20.0));

            assertClose(1.0 * 3.0 * 1.5, out.roomTrim, "halva vägen till målet: förstärkningen 1,5 gånger");
        }

        @Test
        @DisplayName("Över målet räknas rummet med vanlig förstärkning även när bandet är noll")
        void noRecoveryGainAboveTheTarget() {
            Tuning tuning = new Tuning();
            tuning.learnEnabled = false;
            tuning.roomGain = 3.0;
            tuning.coastComfortBand = 0.0;
            tuning.coastRecoveryGain = 2.0;
            LearnedState state = new LearnedState();
            state.recovering = true;

            ControlOutput out = made(tuning, state).step(room(21.5));

            assertClose(-1.5, out.roomTrim, "0,5 grader för varmt gånger 3");
            assertFalse(state.recovering, "målet är nått");
        }

        @Test
        @DisplayName("Sparläget nollställer sina klockor och sätter återhämtningen")
        void coastingResetsItsClocks() {
            Tuning tuning = new Tuning();
            tuning.learnEnabled = false;
            LearnedState state = new LearnedState();
            state.secondsLearningHold = 500.0;
            state.learningHoldCell = "cell";
            state.secondsSteady = 900.0;
            HeatingController loop = new HeatingController(tuning, state, null, null, null, null) {
                @Override
                String coast(ControlInputs inputs, Double indoor, String mode, ControlOutput out) {
                    return new String(Model.MODE_COAST);
                }
            };

            ControlOutput out = loop.step(room(21.0));

            assertEquals(Model.MODE_COAST, out.mode);
            assertEquals(0.0, state.secondsSinceCoast);
            assertEquals(0.0, state.secondsLearningHold);
            assertNull(state.learningHoldCell);
            assertTrue(state.recovering, "även när rummet är på målet");
            assertEquals(0.0, state.secondsSteady);
            assertEquals("mode:coast", out.learning.get(Model.LEARN_CURVE).why());
        }

        @Test
        @DisplayName("Nödkörning avslutar sparläget, och exakt på målet är återhämtningen klar")
        void emergencyEndsTheCoastAndTheTargetTheRecovery() {
            Tuning tuning = new Tuning();
            tuning.learnEnabled = false;
            LearnedState state = new LearnedState();
            state.coasting = true;
            ControlInputs input = room(21.0);
            input.emergency = Model.EMERGENCY_VALVE;
            made(tuning, state).step(input);
            assertFalse(state.coasting);

            state = new LearnedState();
            state.recovering = true;
            made(tuning, state).step(room(21.0));
            assertFalse(state.recovering);
        }

        @Test
        @DisplayName("Ett kallt hus som ännu stiger väntar vidare: den snabba temperaturen mot den långsamma")
        void aWarmingHouseKeepsWaiting() {
            Tuning tuning = new Tuning();
            tuning.learnTargetWaitMaxSeconds = 60.0;
            LearnedState state = new LearnedState();
            state.coldAfter = "off";
            state.secondsCold = 100.0;
            state.indoor.update(20.5, 0.0);
            state.indoorSlow.update(19.5, 0.0);

            made(tuning, state).step(room(20.5));

            assertEquals("off", state.coldAfter);
        }

        static ControlInputs room(double temperature) {
            ControlInputs input = new ControlInputs(30.0);
            input.outdoor = -5.0;
            input.flow = 45.0;
            input.ret = 38.0;
            input.indoor.add(new SensorReading("rum", temperature));
            return input;
        }
    }

    @Nested
    @Tag("python")
    class SameAsPython {

        @ParameterizedTest
        @CsvFileSource(resources = "/cycle.csv", delimiter = ';', numLinesToSkip = 1, nullValues = "",
                ignoreLeadingAndTrailingWhitespace = false, maxCharsPerColumn = 65536)
        void sameCycle(String name, String tuningCell, String stateCell, String firstInputs, String inputs,
                       String mode, String reason, String flowSetpoint, String commandPosition, String position,
                       String failsafeFlow, String flowError, String curveFlow, String roomTrim,
                       String overrideTrim, String deltaTrim, String indoorFused, String indoorSlow,
                       String outdoorFiltered, String curveOutdoor, String outdoorSummer, String delta,
                       String deltaExpected, String demand, String effectiveSlope, String effectiveKp,
                       String heatSource, String coldBoilerCap, String flags, String degraded, String learning,
                       String stateAfter) {
            Tuning tuning = Model.tuningFromDict(dict(tuningCell));
            LearnedState state = LearnedState.fromDict(dict(stateCell), tuning);
            HeatingController loop = made(tuning, state);

            if (firstInputs != null) {
                loop.step(inputs(firstInputs));
                Map<String, Object> stored = loop.state.asDict();
                state = LearnedState.fromDict(stored, tuning);
                assertSameDict(stored, state.asDict(), name + ": persisted state");
                loop = made(tuning, state);
            }

            ControlOutput out = loop.step(inputs(inputs));

            sameOutput(out, mode, reason, flowSetpoint, commandPosition, position, failsafeFlow, flowError,
                    curveFlow, roomTrim, overrideTrim, deltaTrim, indoorFused, indoorSlow, outdoorFiltered,
                    curveOutdoor, outdoorSummer, delta, deltaExpected, demand, effectiveSlope, effectiveKp,
                    heatSource, coldBoilerCap, flags, degraded, learning, name);
            assertSameDict(dict(stateAfter), stateFields(loop.state), name + ": state");
        }

        /** Rows of run_cycles.csv by run: no cell holds a semicolon or a quote, so a split reads them. */
        static final Map<String, List<String[]>> CYCLES = cycles();

        static Map<String, List<String[]>> cycles() {
            Map<String, List<String[]>> runs = new LinkedHashMap<>();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                    ControllerCycleTest.class.getResourceAsStream("/run_cycles.csv"), StandardCharsets.UTF_8))) {
                reader.readLine();
                for (String line = reader.readLine(); line != null; line = reader.readLine()) {
                    String[] cells = line.split(";", -1);
                    runs.computeIfAbsent(cells[0], run -> new ArrayList<>()).add(cells);
                }
            } catch (IOException e) {
                throw new IllegalStateException("run_cycles.csv", e);
            }
            return runs;
        }

        static String cell(String text) {
            return text.isEmpty() ? null : text;
        }

        @SuppressWarnings("unchecked")
        @DisplayName("Femtio cykler i rad, med omstarter på vägen, ger samma svar varje cykel")
        @ParameterizedTest(name = "körning {0}: {1}")
        @CsvFileSource(resources = "/runs.csv", delimiter = ';', numLinesToSkip = 1, nullValues = "",
                ignoreLeadingAndTrailingWhitespace = false, maxCharsPerColumn = 65536)
        void sameRun(String run, String kind, String tuningCell, String stateCell, String pointOps,
                     String stateAfter, String sunTermAfter, String sunFitAfter, String hoursAt,
                     String fitSlope, String tableStatus) {
            Tuning tuning = Model.tuningFromDict(dict(tuningCell));
            HeatingController loop = made(tuning, LearnedState.fromDict(dict(stateCell), tuning));
            for (String op : pointOps == null ? new String[0] : pointOps.split("\\|")) {
                String[] f = op.split(",", -1);
                loop.points.add(required(f[0]), required(f[1]), number(f[2]), number(f[3]), required(f[4]));
            }

            List<String[]> cycles = CYCLES.get(run);
            assertNotNull(cycles, "cykler för körning " + run);
            assertEquals(50, cycles.size(), "cykler i körning " + run);
            for (String[] c : cycles) {
                String name = "körning " + run + " (" + kind + "), cykel " + c[1];
                if (bool(c[2])) {
                    LearnedState restored = LearnedState.fromDict(loop.state.asDict(), tuning);
                    loop = new HeatingController(tuning, restored, null, null, null, loop.points);
                }
                ControlOutput out = loop.step(inputs(c[3]));
                sameOutput(out, c[4], c[5], c[6], c[7], c[8], c[9], c[10], c[11], c[12], c[13], c[14], c[15],
                        c[16], c[17], c[18], c[19], c[20], c[21], c[22], c[23], c[24], cell(c[25]), c[26],
                        c[27], c[28], c[29], name);
            }

            Map<String, Object> after = new LinkedHashMap<>(loop.state.asDict());
            Map<String, Object> sun = new LinkedHashMap<>((Map<String, Object>) after.remove("sun_term"));
            Object sunFit = sun.remove("fit");
            String name = "körning " + run + " (" + kind + "), efteråt";
            assertSameDict(dict(stateAfter), after, 1e-7, name);
            assertSameDict(dict(sunTermAfter), sun, 1e-7, name + ": solens del");
            assertSameDict(dict(sunFitAfter), sunFit, 1e-7, name + ": solens anpassning");
            assertClose(number(hoursAt), loop.points.hoursAt(-8.0, 1.0), name + ": timmar i tabellen");
            assertEquals(fitSlope != null, loop.tableFit != null, name + ": tabellen har en anpassning");
            if (fitSlope != null) {
                assertClose(number(fitSlope), loop.tableFit.slope(), 1e-7, name + ": tabellens lutning");
            }
            assertEquals(tableStatus, loop.tableStatus(), name + ": tabellens läge");
        }
    }
}
