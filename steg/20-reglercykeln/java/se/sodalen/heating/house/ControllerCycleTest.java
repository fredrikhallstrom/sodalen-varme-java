package se.sodalen.heating.house;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static se.sodalen.heating.house.Stored.assertClose;
import static se.sodalen.heating.house.Stored.assertSameDict;
import static se.sodalen.heating.house.Stored.bool;
import static se.sodalen.heating.house.Stored.dict;
import static se.sodalen.heating.house.Stored.nullableBool;
import static se.sodalen.heating.house.Stored.number;
import static se.sodalen.heating.house.Stored.required;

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
    }
}
