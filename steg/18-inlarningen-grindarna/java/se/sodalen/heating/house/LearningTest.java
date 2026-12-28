package se.sodalen.heating.house;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static se.sodalen.heating.house.Model.LEARN_CURVE;
import static se.sodalen.heating.house.Model.LEARN_SUN;
import static se.sodalen.heating.house.Model.MODE_COAST;
import static se.sodalen.heating.house.Model.MODE_HEATING;
import static se.sodalen.heating.house.Model.MODE_OFF;
import static se.sodalen.heating.house.Model.MODE_WARM;
import static se.sodalen.heating.house.Model.ROLE_ROOM;
import static se.sodalen.heating.house.HeatingController.SUN_RULE_LIGHT;
import static se.sodalen.heating.house.HeatingController.SUN_RULE_NONE;
import static se.sodalen.heating.house.HeatingController.SUN_RULE_TERM;
import static se.sodalen.heating.house.Stored.assertClose;
import static se.sodalen.heating.house.Stored.assertSameDict;
import static se.sodalen.heating.house.Stored.bool;
import static se.sodalen.heating.house.Stored.dict;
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
import se.sodalen.heating.curve.CurveFit;
import se.sodalen.heating.estimate.Ewma;
import se.sodalen.heating.estimate.Regression;

@DisplayName("Regulatorns inlärning och grindar")
class LearningTest {

    static final double DT = 30.0;

    static HeatingController made(Tuning tuning, LearnedState state) {
        HeatingController loop = new HeatingController(tuning, state, null, null, null, null);
        loop.out = new ControlOutput();
        return loop;
    }

    static HeatingController made(Tuning tuning) {
        return made(tuning, new LearnedState());
    }

    static HeatingController made() {
        return made(new Tuning());
    }

    static ControlInputs inputs() {
        return inputs(DT, 45.0, -5.0, 50.0);
    }

    static ControlInputs inputs(double dt, Double flow, Double outdoor, Double position) {
        ControlInputs inputs = new ControlInputs(dt);
        inputs.flow = flow;
        inputs.outdoor = outdoor;
        inputs.position = position;
        return inputs;
    }

    static void openTimers(LearnedState state) {
        state.secondsSinceOverride = 1e6;
        state.secondsSinceCoast = 1e6;
        state.secondsSinceSun = 1e6;
        state.secondsSinceSweep = 1e6;
        state.secondsSinceShortfall = 1e6;
        state.secondsSinceOff = 1e6;
        state.secondsSinceFailsafe = 1e6;
        state.secondsOverTarget = 1e6;
        state.secondsSinceTargetChange = 1e6;
        state.coldAfter = null;
    }

    static HeatingController gateLoop() {
        Tuning tuning = new Tuning();
        tuning.learnAfterOverrideSeconds = 100.0;
        tuning.learnAfterSunSeconds = 100.0;
        tuning.learnAfterSunWarm = 0.3;
        tuning.learnAfterSunMaxSeconds = 600.0;
        tuning.learnAfterFailsafeWarm = 0.3;
        tuning.learnAfterFailsafeMaxSeconds = 600.0;
        tuning.learnOverTarget = 0.3;
        tuning.learnOverTargetMaxSeconds = 600.0;
        tuning.learnSettleSeconds = 100.0;
        LearnedState state = new LearnedState();
        openTimers(state);
        return made(tuning, state);
    }

    static Gate gate(HeatingController loop, ControlInputs inputs, double dt, double demand,
                     Double indoorSlow, double flowSetpoint, double position, String sunRule) {
        Gate result = loop.evidenceGate(inputs, dt, demand, indoorSlow, flowSetpoint, position, sunRule);
        assertNotNull(result, "evidenceGate svarade null; kontrollera att stubben är skriven");
        return result;
    }

    static void expectGate(String why, Double left, HeatingController loop, ControlInputs inputs,
                           double dt, double demand, Double indoorSlow, double flowSetpoint,
                           double position, String sunRule) {
        Gate result = gate(loop, inputs, dt, demand, indoorSlow, flowSetpoint, position, sunRule);
        assertEquals(why, result.why(), "första stängda grinden");
        assertClose(left, result.left(), "sekunder kvar");
    }

    /** The step-18 portion of a cycle: learn first, then hold or release a cold cause. */
    static ControlOutput cycle(HeatingController loop, ControlInputs inputs, String mode, Double indoor,
                               Double indoorSlow, double dt, double demand, double flowSetpoint, double position) {
        ControlOutput out = new ControlOutput();
        out.flowSetpoint = flowSetpoint;
        loop.out = out;
        if (MODE_HEATING.equals(mode)) {
            loop.learn(inputs, dt, demand, indoorSlow, flowSetpoint, position);
        }
        loop.coldUntilTarget(mode, inputs, indoor, indoorSlow, dt, out);
        return out;
    }

    static SunTerm taughtSunTerm() {
        SunTerm term = new SunTerm();
        for (int hour = 0; hour < 60; hour++) {
            double demand = 0.3 + 0.3 * (hour % 5) / 4.0;
            double light = new double[]{0.3, 0.1, 0.0}[hour % 3];
            double noise = ((hour * 37) % 11 - 5) / 100.0;
            term.observe(demand, light, 0.1 - 4.0 * light + noise, 3600.0);
        }
        assertTrue(term.known(0.5, 0.0, 0.1), "soltermen ska ha en användbar anpassning");
        return term;
    }

    static CurveFit table(boolean steerable) {
        List<Double> chain = steerable
                ? List.of(-17.0, -13.0, -9.0, -5.0, -1.0)
                : List.of();
        return new CurveFit(0.9, 21.0, 0.8, -17.0, chain.size(), List.of(), chain);
    }

    @Nested
    class TheFellShort {

        @Test
        @DisplayName("Kräver värmeläge, tillopp och ett fel över gränsen")
        void onlyHeatingWithAnExcessiveFlowError() {
            Tuning tuning = new Tuning();
            tuning.learnMaxFlowError = 3.0;
            LearnedState state = new LearnedState();
            state.position = 100.0;
            HeatingController loop = made(tuning, state);

            assertTrue(loop.fellShort(new String(MODE_HEATING), inputs(DT, 41.99, -5.0, null), 45.0));
            assertFalse(loop.fellShort(MODE_WARM, inputs(DT, 30.0, -5.0, 100.0), 45.0));
            assertFalse(loop.fellShort(MODE_HEATING, inputs(DT, null, -5.0, 100.0), 45.0));
            assertFalse(loop.fellShort(MODE_HEATING, inputs(DT, 30.0, -5.0, 100.0), null));
            assertFalse(loop.fellShort(MODE_HEATING, inputs(DT, 42.0, -5.0, 100.0), 45.0),
                    "exakt tre grader är inte mer än tre");
        }

        @Test
        @DisplayName("Använder rapporterat läge, annars regulatorns läge")
        void positionAndSavedPosition() {
            Tuning tuning = new Tuning();
            tuning.learnPositionMargin = 3.0;
            tuning.learnMaxFlowError = 3.0;
            LearnedState state = new LearnedState();
            state.position = 96.0;
            HeatingController loop = made(tuning, state);

            assertFalse(loop.fellShort(MODE_HEATING, inputs(DT, 40.0, -5.0, 96.99), 45.0));
            assertTrue(loop.fellShort(MODE_HEATING, inputs(DT, 40.0, -5.0, 97.0), 45.0));
            assertFalse(loop.fellShort(MODE_HEATING, inputs(DT, 40.0, -5.0, null), 45.0),
                    "utan rapporterat läge används sparade 96 %, under gränsen 97 %");
        }

        @Test
        @DisplayName("Pannans cap ersätter det vanliga öppna ändläget")
        void coldBoilerCap() {
            Tuning tuning = new Tuning();
            tuning.learnPositionMargin = 2.0;
            tuning.learnMaxFlowError = 3.0;
            HeatingController loop = made(tuning);

            assertTrue(loop.fellShort(MODE_HEATING, inputs(DT, 30.0, -5.0, 18.0), 45.0, 20.0));
            assertFalse(loop.fellShort(MODE_HEATING, inputs(DT, 30.0, -5.0, 17.99), 45.0, 20.0));
            assertFalse(loop.fellShort(MODE_HEATING, inputs(DT, 42.0, -5.0, 20.0), 45.0, 20.0));
        }
    }

    @Nested
    class TheWarming {

        @Test
        @DisplayName("Jämför den snabba och långsamma temperaturen per timme")
        void usesTheDifferenceBetweenFilterSpans() {
            Tuning tuning = new Tuning();
            tuning.indoorFilterSeconds = 3600.0;
            tuning.indoorSlowFilterSeconds = 7200.0;
            tuning.learnTargetWarming = 0.5;
            HeatingController loop = made(tuning);

            assertTrue(loop.warming(20.5, 20.0), "gränsen räknas med");
            assertFalse(loop.warming(20.499, 20.0));
        }

        @Test
        @DisplayName("Saknade värden och ett noll- eller negativt spann stänger inte väntan")
        void missingValuesAndInvalidSpanAreNotWarming() {
            Tuning tuning = new Tuning();
            tuning.indoorFilterSeconds = 3600.0;
            tuning.indoorSlowFilterSeconds = 3600.0;
            HeatingController sameSpan = made(tuning);
            assertFalse(sameSpan.warming(21.0, 20.0));
            assertFalse(sameSpan.warming(null, 20.0));
            assertFalse(sameSpan.warming(21.0, null));

            tuning.indoorSlowFilterSeconds = 1800.0;
            HeatingController reversed = made(tuning);
            assertFalse(reversed.warming(21.0, 20.0));
        }
    }

    @Nested
    class TheColdHouse {

        @Test
        @DisplayName("Väljer sotning, sparläge, kortfall och av i den ordningen")
        void causePriorityAndNewCauseReset() {
            Tuning tuning = new Tuning();
            tuning.learnPositionMargin = 3.0;
            tuning.learnMaxFlowError = 3.0;
            LearnedState state = new LearnedState();
            state.coldAfter = "off";
            state.secondsCold = 300.0;
            HeatingController loop = made(tuning, state);
            ControlInputs input = inputs(DT, 30.0, -5.0, 100.0);
            input.sweeping = true;
            ControlOutput out = new ControlOutput();
            out.flowSetpoint = 45.0;
            loop.coldUntilTarget(MODE_OFF, input, 19.0, 19.0, DT, out);
            assertEquals("sweep", state.coldAfter);
            assertEquals(0.0, state.secondsCold, 0.0, "en ny orsak nollställer klockan");

            state.coldAfter = null;
            input.sweeping = false;
            loop.coldUntilTarget(MODE_COAST, input, 19.0, 19.0, DT, out);
            assertEquals("coast", state.coldAfter);
            state.coldAfter = null;
            loop.coldUntilTarget(MODE_HEATING, input, 19.0, 19.0, DT, out);
            assertEquals("shortfall", state.coldAfter);
            state.coldAfter = null;
            loop.coldUntilTarget(MODE_OFF, input, 19.0, 19.0, DT, out);
            assertEquals("off", state.coldAfter);
        }

        @Test
        @DisplayName("Håller bara den pågående orsaken på noll medan huset är kallt")
        void holdsEachCauseClockAtZero() {
            for (String cause : List.of("sweep", "coast", "shortfall", "off")) {
                Tuning tuning = new Tuning();
                LearnedState state = new LearnedState();
                openTimers(state);
                state.coldAfter = cause;
                state.secondsCold = 100.0;
                state.secondsSinceSweep = 800.0;
                state.secondsSinceCoast = 800.0;
                state.secondsSinceShortfall = 800.0;
                state.secondsSinceOff = 800.0;
                HeatingController loop = made(tuning, state);
                cycle(loop, inputs(), MODE_HEATING, 20.0, 20.0, DT, 0.5, 45.0, 50.0);

                assertEquals(cause, state.coldAfter, cause);
                assertEquals(130.0, state.secondsCold, 0.0, cause + ": secondsCold");
                double held = switch (cause) {
                    case "sweep" -> state.secondsSinceSweep;
                    case "coast" -> state.secondsSinceCoast;
                    case "shortfall" -> state.secondsSinceShortfall;
                    default -> state.secondsSinceOff;
                };
                assertEquals(0.0, held, 0.0, cause + ": rätt klocka hålls på noll");
            }
        }

        @Test
        @DisplayName("Målet släpper direkt; maxväntan kräver dessutom att huset har slutat stiga")
        void targetAndLongestWait() {
            Tuning tuning = new Tuning();
            tuning.learnTargetWaitMaxSeconds = 120.0;
            LearnedState atTarget = new LearnedState();
            atTarget.coldAfter = "coast";
            atTarget.secondsCold = 90.0;
            HeatingController loop = made(tuning, atTarget);
            ControlOutput out = new ControlOutput();
            out.flowSetpoint = 45.0;
            loop.coldUntilTarget(MODE_HEATING, inputs(), tuning.roomTarget, 20.0, DT, out);
            assertNull(atTarget.coldAfter, "exakt rumsmål räcker");

            LearnedState stopped = new LearnedState();
            stopped.coldAfter = "off";
            stopped.secondsCold = 90.0;
            loop = made(tuning, stopped);
            loop.coldUntilTarget(MODE_HEATING, inputs(), 20.0, 20.0, DT, out);
            assertNull(stopped.coldAfter, "väntan släpper vid >= max när huset stannat");

            tuning.learnTargetWarming = 0.3;
            LearnedState climbing = new LearnedState();
            climbing.coldAfter = "sweep";
            climbing.secondsCold = 120.0;
            loop = made(tuning, climbing);
            loop.coldUntilTarget(MODE_HEATING, inputs(), 20.6, 20.0, DT, out);
            assertEquals("sweep", climbing.coldAfter, "ett varmt hus som fortfarande stiger får vänta");
            assertEquals(0.0, climbing.secondsSinceSweep, 0.0);
        }
    }

    @Nested
    class TheEvidenceGate {

        @Test
        @DisplayName("Saknat inomhus, ofullständig givare, utomhus och överstyrning")
        void sensorAndOverrideGates() {
            HeatingController loop = gateLoop();
            ControlInputs input = inputs();
            expectGate("no_indoor", null, loop, input, 0.0, 0.5, 21.0, 45.0, 50.0, SUN_RULE_LIGHT);
            expectGate("no_indoor", null, loop, input, DT, 0.5, null, 45.0, 50.0, SUN_RULE_LIGHT);

            loop = gateLoop();
            loop.out.indoorReadings.add(new FusedSensor("rum", ROLE_ROOM, 21.0, null, 1.0));
            expectGate("indoor_partial", null, loop, input, DT, 0.5, 21.0, 45.0, 50.0, SUN_RULE_LIGHT);
            loop.out.indoorReadings.clear();
            loop.out.indoorReadings.add(new FusedSensor("avstängd", ROLE_ROOM, null, null, 1.0,
                    false, 0.0, false, false));
            expectGate("", null, loop, input, DT, 0.5, 21.0, 45.0, 50.0, SUN_RULE_LIGHT);

            input.outdoor = null;
            expectGate("no_outdoor", null, loop, input, DT, 0.5, 21.0, 45.0, 50.0, SUN_RULE_LIGHT);
            input.outdoor = -5.0;
            input.overrideActive = true;
            expectGate("override", null, loop, input, DT, 0.5, 21.0, 45.0, 50.0, SUN_RULE_LIGHT);
        }

        @Test
        @DisplayName("En stängd grind tidigare i ordningen vinner")
        void firstClosedGateWins() {
            HeatingController loop = gateLoop();
            ControlInputs input = inputs();
            input.overrideActive = true;
            input.sweeping = true;
            loop.state.secondsSinceOverride = 0.0;
            loop.state.coldAfter = "sweep";
            expectGate("override", null, loop, input, DT, 0.5, 21.0, 45.0, 50.0, SUN_RULE_LIGHT);

            input.overrideActive = false;
            loop.state.secondsSinceOverride = 100.0;
            expectGate("sweeping", null, loop, input, DT, 0.5, 21.0, 45.0, 50.0, SUN_RULE_LIGHT);

            input.sweeping = false;
            expectGate("sweep_cold", null, loop, input, DT, 0.5, 21.0, 45.0, 50.0, SUN_RULE_LIGHT);

            loop.state.coldAfter = null;
            loop.state.secondsSinceSweep = 99.0;
            loop.state.secondsSinceShortfall = 0.0;
            expectGate("after_sweep", 1.0, loop, input, DT, 0.5, 21.0, 45.0, 50.0, SUN_RULE_LIGHT);
        }

        @Test
        @DisplayName("Varje väntan är stängd före sin gräns och öppen på gränsen")
        void waitBoundaries() {
            HeatingController loop = gateLoop();
            ControlInputs input = inputs();

            loop.state.secondsSinceOverride = 99.0;
            expectGate("after_override", 1.0, loop, input, DT, 0.5, 21.0, 45.0, 50.0, SUN_RULE_LIGHT);
            loop.state.secondsSinceOverride = 100.0;
            expectGate("", null, loop, input, DT, 0.5, 21.0, 45.0, 50.0, SUN_RULE_LIGHT);

            loop.state.secondsSinceSweep = 99.0;
            expectGate("after_sweep", 1.0, loop, input, DT, 0.5, 21.0, 45.0, 50.0, SUN_RULE_LIGHT);
            loop.state.secondsSinceSweep = 100.0;
            expectGate("", null, loop, input, DT, 0.5, 21.0, 45.0, 50.0, SUN_RULE_LIGHT);

            loop.state.secondsSinceShortfall = 99.0;
            expectGate("after_shortfall", 1.0, loop, input, DT, 0.5, 21.0, 45.0, 50.0, SUN_RULE_LIGHT);
            loop.state.secondsSinceShortfall = 100.0;
            expectGate("", null, loop, input, DT, 0.5, 21.0, 45.0, 50.0, SUN_RULE_LIGHT);

            loop.state.secondsSinceOff = 99.0;
            expectGate("after_off", 1.0, loop, input, DT, 0.5, 21.0, 45.0, 50.0, SUN_RULE_LIGHT);
            loop.state.secondsSinceOff = 100.0;
            expectGate("", null, loop, input, DT, 0.5, 21.0, 45.0, 50.0, SUN_RULE_LIGHT);

            loop.state.secondsSinceCoast = 99.0;
            expectGate("after_coast", 1.0, loop, input, DT, 0.5, 21.0, 45.0, 50.0, SUN_RULE_LIGHT);
            loop.state.secondsSinceCoast = 100.0;
            expectGate("", null, loop, input, DT, 0.5, 21.0, 45.0, 50.0, SUN_RULE_LIGHT);

            loop.state.secondsSinceFailsafe = 99.0;
            expectGate("after_failsafe", 1.0, loop, input, DT, 0.5, 21.0, 45.0, 50.0, SUN_RULE_LIGHT);
            loop.state.secondsSinceFailsafe = 100.0;
            expectGate("", null, loop, input, DT, 0.5, 21.0, 45.0, 50.0, SUN_RULE_LIGHT);
        }

        @Test
        @DisplayName("Pannans återvärme, solen och övertemperatur har sina egna tak")
        void warmAndSunWaits() {
            HeatingController loop = gateLoop();
            ControlInputs input = inputs();
            loop.state.secondsSinceFailsafe = 200.0;
            expectGate("failsafe_warm", 400.0, loop, input, DT, 0.5, 21.4, 45.0, 50.0, SUN_RULE_LIGHT);
            loop.state.secondsSinceFailsafe = 600.0;
            expectGate("", null, loop, input, DT, 0.5, 21.4, 45.0, 50.0, SUN_RULE_LIGHT);

            loop.state.secondsSinceSun = 0.0;
            expectGate("sun", null, loop, input, DT, 0.5, 21.0, 45.0, 50.0, SUN_RULE_LIGHT);
            loop.state.secondsSinceSun = -1.0;
            expectGate("sun", null, loop, input, DT, 0.5, 21.0, 45.0, 50.0, SUN_RULE_LIGHT);
            loop.state.secondsSinceSun = 99.0;
            expectGate("after_sun", 1.0, loop, input, DT, 0.5, 21.0, 45.0, 50.0, SUN_RULE_LIGHT);
            loop.state.secondsSinceSun = 100.0;
            expectGate("", null, loop, input, DT, 0.5, 21.0, 45.0, 50.0, SUN_RULE_LIGHT);
            loop.state.secondsSinceSun = 200.0;
            expectGate("sun_warm", 400.0, loop, input, DT, 0.5, 21.4, 45.0, 50.0, SUN_RULE_LIGHT);
            loop.state.secondsSinceSun = 600.0;
            expectGate("", null, loop, input, DT, 0.5, 21.4, 45.0, 50.0, SUN_RULE_LIGHT);

            loop.state.secondsOverTarget = 599.0;
            expectGate("over_target", 1.0, loop, input, DT, 0.5, 21.4, 45.0, 50.0, SUN_RULE_NONE);
            loop.state.secondsOverTarget = 600.0;
            expectGate("", null, loop, input, DT, 0.5, 21.4, 45.0, 50.0, SUN_RULE_NONE);
        }

        @Test
        @DisplayName("Solregler jämförs med värde, och null solvärme blir noll")
        void sunRulesAndNullHeat() {
            HeatingController loop = gateLoop();
            ControlInputs input = inputs();
            loop.state.secondsSinceSun = 0.0;
            expectGate("", null, loop, input, DT, 0.5, 21.0, 45.0, 50.0, new String(SUN_RULE_NONE));
            expectGate("sun", null, loop, input, DT, 0.5, 21.0, 45.0, 50.0, new String(SUN_RULE_TERM));

            loop.state.sunTerm = taughtSunTerm();
            assertNull(loop.state.sunHeat.value(), "ingen solvärme har observerats");
            expectGate("", null, loop, input, DT, 0.5, 21.0, 45.0, 50.0, new String(SUN_RULE_TERM));
        }

        @Test
        @DisplayName("Demand, leverans och ventilens arbetsområde stänger sist")
        void demandFlowAndValveGates() {
            HeatingController loop = gateLoop();
            ControlInputs input = inputs();
            loop.state.secondsSinceSun = 1e6;
            loop.state.secondsSinceTargetChange = 99.0;
            expectGate("target_changed", 1.0, loop, input, DT, 0.5, 21.0, 45.0, 50.0, SUN_RULE_NONE);
            loop.state.secondsSinceTargetChange = 101.0;
            expectGate("low_demand", null, loop, input, DT, 0.149, 21.0, 45.0, 50.0, SUN_RULE_NONE);
            expectGate("", null, loop, input, DT, 0.15, 21.0, 45.0, 50.0, SUN_RULE_NONE);
            expectGate("flow_off", null, loop, inputs(DT, 41.99, -5.0, 50.0), DT, 0.5,
                    21.0, 45.0, 50.0, SUN_RULE_NONE);
            expectGate("flow_off", null, loop, inputs(DT, null, -5.0, 50.0), DT, 0.5, 21.0,
                    45.0, 50.0, SUN_RULE_NONE);
            expectGate("", null, loop, input, DT, 0.5, 21.0, 45.0, 3.0, SUN_RULE_NONE);
            expectGate("", null, loop, input, DT, 0.5, 21.0, 45.0, 97.0, SUN_RULE_NONE);
            expectGate("valve_end", null, loop, input, DT, 0.5, 21.0, 45.0, 2.99, SUN_RULE_NONE);
        }
    }

    @Nested
    class TheMayLearn {

        @Test
        @DisplayName("GatesOpen bortser från knappen; mayLearn kräver den")
        void separatesEvidenceFromEnable() {
            Tuning tuning = new Tuning();
            tuning.learnEnabled = false;
            LearnedState state = new LearnedState();
            openTimers(state);
            HeatingController loop = made(tuning, state);
            ControlInputs input = inputs();

            assertTrue(loop.evidenceGatesOpen(input, DT, 0.5, 21.0, 45.0, 50.0));
            assertFalse(loop.mayLearn(input, DT, 0.5, 21.0, 45.0, 50.0));
            state.secondsSinceTargetChange = 0.0;
            assertFalse(loop.evidenceGatesOpen(input, DT, 0.5, 21.0, 45.0, 50.0));
        }
    }

    @Nested
    class TheRaiseCurveAt {

        @Test
        @DisplayName("En positiv korrigering över balansen mäts en grad under den")
        void positiveSupplyUsesTheColdSideOfTheBalance() {
            Tuning tuning = new Tuning();
            tuning.learnBalanceScale = 3.0;
            tuning.learnSlopeScale = 0.05;
            LearnedState state = new LearnedState();
            state.balanceShift = -1.0;
            state.slopeTrim = 0.1;
            HeatingController loop = made(tuning, state);
            double balance = loop.balance();
            double slope = loop.effectiveSlope();
            double outdoor = balance + 12.0;
            double adjusted = balance - 1.0;
            double perBalance = loop.curveFlow(adjusted, slope, balance + 0.5)
                    - loop.curveFlow(adjusted, slope, balance - 0.5);
            double perSlope = (loop.curveFlow(adjusted, slope + 0.01, balance)
                    - loop.curveFlow(adjusted, slope - 0.01, balance)) / 0.02;
            double weightBalance = Math.pow(perBalance * tuning.learnBalanceScale, 2.0);
            double weightSlope = Math.pow(perSlope * tuning.learnSlopeScale, 2.0);
            double room = weightBalance + weightSlope;
            double expectedBalance = Math.max(tuning.balanceShiftMin, Math.min(tuning.balanceShiftMax,
                    state.balanceShift + 2.0 * perBalance * Math.pow(tuning.learnBalanceScale, 2.0) / room));
            double expectedSlope = Math.max(tuning.slopeMin - tuning.curveSlope,
                    Math.min(tuning.slopeMax - tuning.curveSlope,
                            state.slopeTrim + 2.0 * perSlope * Math.pow(tuning.learnSlopeScale, 2.0) / room));

            loop.raiseCurveAt(outdoor, 2.0, true);

            assertClose(expectedBalance, state.balanceShift, "balansens del");
            assertClose(expectedSlope, state.slopeTrim, "lutningens del");
        }

        @Test
        @DisplayName("Lutningen står still när slopeToo är falskt, men dess vikt finns kvar")
        void balanceOnlyUsesTheFullRoom() {
            Tuning tuning = new Tuning();
            tuning.learnBalanceScale = 3.0;
            tuning.learnSlopeScale = 0.3;
            LearnedState state = new LearnedState();
            state.balanceShift = 0.2;
            state.slopeTrim = 0.1;
            HeatingController loop = made(tuning, state);
            double balance = loop.balance();
            double slope = loop.effectiveSlope();
            double outdoor = -5.0;
            double supply = -1.0;
            double perBalance = loop.curveFlow(outdoor, slope, balance + 0.5)
                    - loop.curveFlow(outdoor, slope, balance - 0.5);
            double perSlope = (loop.curveFlow(outdoor, slope + 0.01, balance)
                    - loop.curveFlow(outdoor, slope - 0.01, balance)) / 0.02;
            double room = Math.pow(perBalance * tuning.learnBalanceScale, 2.0)
                    + Math.pow(perSlope * tuning.learnSlopeScale, 2.0);
            double expectedBalance = state.balanceShift + supply * perBalance
                    * Math.pow(tuning.learnBalanceScale, 2.0) / room;
            double oldSlopeTrim = state.slopeTrim;

            loop.raiseCurveAt(outdoor, supply, false);

            assertClose(expectedBalance, state.balanceShift, "lutningens vikt ska fortfarande ingå i room");
            assertEquals(oldSlopeTrim, state.slopeTrim, 0.0, "slopeToo=false får inte flytta lutningen");
        }

        @Test
        @DisplayName("En negativ korrigering flyttar inte utetemperaturen till balansens kalla sida")
        void negativeSupplyOnFlatSideDoesNothing() {
            HeatingController loop = made();
            double balance = loop.balance();
            double oldBalance = loop.state.balanceShift;
            double oldSlope = loop.state.slopeTrim;

            loop.raiseCurveAt(balance + 5.0, -1.0, true);

            assertEquals(oldBalance, loop.state.balanceShift, 0.0);
            assertEquals(oldSlope, loop.state.slopeTrim, 0.0);
        }
    }

    @Nested
    class TheRegression {

        @Test
        @DisplayName("levelFit får noll klocktid så att äldre nivåprov inte bleknar")
        void levelFitDoesNotFadeWithTheCycle() {
            Tuning tuning = new Tuning();
            tuning.learnBalanceScale = 0.0;
            tuning.learnSlopeScale = 0.0;
            tuning.learnLevelHorizonSeconds = 3600.0;
            LearnedState state = new LearnedState();
            HeatingController loop = made(tuning, state);
            state.levelFit = new Regression(tuning.learnLevelHorizonSeconds);
            state.levelFit.add(0.3, 0.2, 0.0);

            loop.learnOffsetAndSlope(0.8, 0.4, 108000.0);

            assertEquals(2.0, state.levelFit.weight(), 0.0,
                    "levelFit får dt=0, även när curveFit får ett långt dt");
        }

        @Test
        @DisplayName("Lutningen kräver en identifierbar regression")
        void slopeWaitsForWeatherVariation() {
            Tuning tuning = new Tuning();
            tuning.learnBalanceScale = 0.0;
            tuning.learnSlopeScale = 0.0;
            tuning.learnOffsetRate = 0.0;
            tuning.learnSlopeRate = 0.0;
            tuning.learnSlopePull = 2.0;
            LearnedState state = new LearnedState();
            HeatingController loop = made(tuning, state);
            state.slopeTrim = 0.4;
            state.curveFit.add(0.4, 0.2, 3600.0);

            loop.learnOffsetAndSlope(0.4, 0.2, 3600.0);
            assertEquals(0.4, state.slopeTrim, 0.0, "ett enda väderläge identifierar ingen lutning");

            state.curveFit = new Regression(tuning.learnHorizonSeconds);
            state.curveFit.add(0.1, 0.1, 3600.0);
            state.curveFit.add(0.5, 0.5, 3600.0);
            state.curveFit.add(0.9, 0.9, 3600.0);
            loop.learnOffsetAndSlope(0.5, 0.5, 3600.0);
            assertEquals(0.0, state.slopeTrim, 1e-12,
                    "min(1.0, learnSlopePull * hours) drar tillbaka hela trimmen högst en gång");
        }

        @Test
        @DisplayName("Lutningssteget roterar kurvan kring medelvädret")
        void slopeChangeDoesNotMoveTheMeanOperatingPoint() {
            Tuning tuning = new Tuning();
            tuning.learnBalanceScale = 3.0;
            tuning.learnSlopeScale = 0.05;
            tuning.learnOffsetRate = 0.08;
            tuning.learnSlopeRate = 0.2;
            LearnedState state = new LearnedState();
            HeatingController loop = made(tuning, state);
            state.curveFit.add(0.2, 0.3, 3600.0);
            state.curveFit.add(0.4, 0.2, 3600.0);
            state.curveFit.add(0.6, 0.1, 3600.0);
            state.slopeTrim = 0.2;
            double outdoor = tuning.roomTarget - 0.4 * tuning.designSpan();
            double balanceBefore = loop.balance();
            double before = loop.curveFlow(outdoor, loop.effectiveSlope(), loop.balance());

            loop.learnOffsetAndSlope(0.4, 0.0, 3600.0);

            double after = loop.curveFlow(outdoor, loop.effectiveSlope(), loop.balance());
            double withoutRotation = loop.curveFlow(outdoor, loop.effectiveSlope(), balanceBefore);
            assertTrue(Math.abs(after - before) < Math.abs(withoutRotation - before),
                    "balansjusteringen ska minska lutningsändringens påverkan vid medelvädret");
        }
    }

    @Nested
    class TheSaturatedBalance {

        @Test
        @DisplayName("Utan både stopp och varmstopp nollas mättnadsklockan")
        void requiresLowerStopAndWarmHouse() {
            Tuning tuning = new Tuning();
            tuning.learnWarmTrapSeconds = 100.0;
            LearnedState state = new LearnedState();
            HeatingController loop = made(tuning, state);
            state.secondsOffsetSaturated = 500.0;

            loop.learnFromSaturatedOffset(1.0, 30.0);
            assertEquals(0.0, state.secondsOffsetSaturated, 0.0);

            state.balanceShift = tuning.balanceShiftMin;
            state.secondsWarm = 99.0;
            state.secondsOffsetSaturated = 500.0;
            loop.learnFromSaturatedOffset(1.0, 30.0);
            assertEquals(0.0, state.secondsOffsetSaturated, 0.0);
        }

        @Test
        @DisplayName("En timmes mättnad ger en knuff och nollställer klockan")
        void oneNudgeAtTheBoundary() {
            Tuning tuning = new Tuning();
            tuning.learnWarmTrapSeconds = 100.0;
            tuning.learnSaturatedSeconds = 3600.0;
            LearnedState state = new LearnedState();
            state.balanceShift = tuning.balanceShiftMin;
            state.secondsWarm = 100.0;
            state.secondsOffsetSaturated = 3590.0;
            HeatingController loop = made(tuning, state);

            loop.learnFromSaturatedOffset(1.0, 10.0);

            double expected = tuning.learnSaturatedSlopeRate * tuning.roomGain / tuning.designSpan();
            assertClose(expected, state.slopeTrim, "den redan samlade timmen används");
            assertEquals(0.0, state.secondsOffsetSaturated, 0.0);
        }

        @Test
        @DisplayName("En halv timme är en halv knuff, inte heltalsdivision")
        void partialHourIsFractional() {
            Tuning tuning = new Tuning();
            tuning.learnWarmTrapSeconds = 100.0;
            tuning.learnSaturatedSeconds = 1800.0;
            LearnedState state = new LearnedState();
            state.balanceShift = tuning.balanceShiftMin;
            state.secondsWarm = 100.0;
            HeatingController loop = made(tuning, state);

            loop.learnFromSaturatedOffset(2.0, 1800.0);

            double expected = tuning.learnSaturatedSlopeRate * 0.5 * tuning.roomGain * 2.0
                    / tuning.designSpan();
            assertClose(expected, state.slopeTrim, "sekunderna delas med 3600.0");
            assertEquals(0.0, state.secondsOffsetSaturated, 0.0);
        }
    }

    @Nested
    class TheTableStatus {

        @Test
        @DisplayName("Statusarna svarar i den ordning de ska åtgärdas")
        void statusOrderAndSteering() {
            Tuning tuning = new Tuning();
            tuning.tableLearning = false;
            tuning.learnEnabled = false;
            HeatingController loop = made(tuning);
            assertEquals("switched_off", loop.tableStatus());
            assertFalse(loop.tableSteers());

            tuning.tableLearning = true;
            assertEquals("learning_off", loop.tableStatus());
            tuning.learnEnabled = true;
            assertEquals("no_fit", loop.tableStatus());
            loop.tableFit = table(false);
            assertEquals("no_chain", loop.tableStatus());
            assertFalse(loop.tableSteers());
            loop.tableFit = table(true);
            assertEquals("steers", loop.tableStatus());
            assertTrue(loop.tableSteers());
        }
    }

    @Nested
    class TheLearn {

        @Test
        @DisplayName("En stängd grind och avstängd inlärning lär inte kurvan")
        void gateAndSwitchReasons() {
            Tuning tuning = new Tuning();
            tuning.learnSunTerm = false;
            LearnedState state = new LearnedState();
            openTimers(state);
            state.secondsSinceSun = 0.0;
            HeatingController loop = made(tuning, state);
            ControlOutput out = cycle(loop, inputs(), MODE_HEATING, 20.0, 20.0, DT, 0.5, 45.0, 50.0);
            LearnerStatus curve = out.learning.get(LEARN_CURVE);
            assertNotNull(curve, "learn ska säga varför kurvan inte lär");
            assertFalse(curve.learning());
            assertEquals("sun", curve.why());
            assertEquals(0.0, state.learnHours, 0.0);

            tuning.learnEnabled = false;
            openTimers(state);
            out = cycle(loop, inputs(), MODE_HEATING, 20.0, 20.0, DT, 0.5, 45.0, 50.0);
            curve = out.learning.get(LEARN_CURVE);
            assertNotNull(curve, "learn ska redovisa avstängningen");
            assertFalse(curve.learning());
            assertEquals("off", curve.why());
        }

        @Test
        @DisplayName("Timmar räknas när tabellen styr och när kurvan lär")
        void hoursCountInBothLearningBranches() {
            Tuning tuning = new Tuning();
            tuning.learnSunTerm = false;
            LearnedState state = new LearnedState();
            openTimers(state);
            state.learnHours = 2.0;
            HeatingController loop = made(tuning, state);
            loop.tableFit = table(true);
            ControlOutput out = cycle(loop, inputs(), MODE_HEATING, 20.0, 20.0, 1800.0,
                    0.5, 45.0, 50.0);
            LearnerStatus tableBranch = out.learning.get(LEARN_CURVE);
            assertNotNull(tableBranch, "learn ska säga att tabellen styr");
            assertFalse(tableBranch.learning());
            assertEquals("table_steers", tableBranch.why());
            assertEquals(2.5, state.learnHours, 0.0);

            loop.tableFit = null;
            openTimers(state);
            out = cycle(loop, inputs(), MODE_HEATING, 20.0, 20.0, 1800.0, 0.5, 45.0, 50.0);
            LearnerStatus learning = out.learning.get(LEARN_CURVE);
            assertNotNull(learning, "learn ska lämna ett kurvbesked");
            assertTrue(learning.learning());
            assertEquals("", learning.why());
            assertEquals(3.0, state.learnHours, 0.0);
        }

        @Test
        @DisplayName("Solens kända del dras av medan kurvan kan lära förbi ljusgrinden")
        void removesKnownSunErrorAndReportsSunOff() {
            Tuning tuning = new Tuning();
            tuning.learnSunError = 10.0;
            tuning.learnBalanceScale = 0.0;
            tuning.learnSlopeScale = 0.0;
            LearnedState state = new LearnedState();
            openTimers(state);
            state.secondsSinceSun = 0.0;
            state.sunTerm = taughtSunTerm();
            state.sunHeat = new Ewma(tuning.sunHeatSeconds, 0.3);
            HeatingController loop = made(tuning, state);
            double expectedError = tuning.roomTarget - 20.0 - state.sunTerm.correction(0.5, 0.3);

            ControlOutput out = cycle(loop, inputs(), MODE_HEATING, 20.0, 20.0, DT,
                    0.5, 45.0, 50.0);

            LearnerStatus curve = out.learning.get(LEARN_CURVE);
            assertNotNull(curve, "learn ska redovisa kurvan");
            assertTrue(curve.learning());
            assertEquals("sun_off", curve.why());
            assertClose(expectedError, state.curveFit.meanY(), "solens korrigering dras av med rätt tecken");
            assertEquals(DT / 3600.0, state.learnHours, 1e-12);
            LearnerStatus sun = out.learning.get(LEARN_SUN);
            assertNotNull(sun, "soltermen ska säga att den samlar observationen");
            assertTrue(sun.learning());
        }
    }

    @Nested
    class TheExactLimits {

        @Test
        @DisplayName("Exakt på gränsen över målet, och exakt på tilloppsfelet, är grinden öppen")
        void warmAndFlowLimitsAreInclusive() {
            HeatingController loop = gateLoop();
            loop.tuning.learnAfterFailsafeWarm = 0.25;
            loop.tuning.learnAfterSunWarm = 0.25;
            loop.tuning.learnOverTarget = 0.25;
            loop.tuning.learnMaxFlowError = 3.0;
            loop.state.secondsSinceFailsafe = 200.0;
            loop.state.secondsSinceSun = 200.0;
            loop.state.secondsOverTarget = 0.0;

            expectGate("", null, loop, inputs(DT, 42.0, -5.0, 50.0), DT, 0.5, 21.25, 45.0, 50.0, SUN_RULE_LIGHT);
        }

        @Test
        @DisplayName("En tyst givare utan vikt gör inte inomhusvärdet ofullständigt")
        void aSilentSensorWithoutWeightDoesNotClose() {
            HeatingController loop = gateLoop();
            loop.out.indoorReadings.add(new FusedSensor("extra", ROLE_ROOM, null, null, 0.0));

            expectGate("", null, loop, inputs(), DT, 0.5, 21.0, 45.0, 50.0, SUN_RULE_LIGHT);
        }

        @Test
        @DisplayName("Lutningens inlärning stannar vid slope_max, i båda lärarna")
        void theSlopeStopsAtItsHighestValue() {
            Tuning tuning = new Tuning();
            tuning.curveSlope = 1.875;
            tuning.slopeMax = 2.0;
            tuning.learnWarmTrapSeconds = 0.0;
            tuning.learnSaturatedSeconds = 0.0;
            LearnedState state = new LearnedState();
            state.balanceShift = tuning.balanceShiftMin;
            HeatingController loop = made(tuning, state);
            loop.learnFromSaturatedOffset(1000.0, 3600.0);
            assertClose(0.125, state.slopeTrim, "knuffen från mättnaden");

            tuning.learnOffsetRate = 0.0;
            tuning.learnBalanceScale = 0.0;
            tuning.learnSlopeRate = 1000.0;
            tuning.learnMinVariance = 0.0001;
            state = new LearnedState();
            for (double demand : new double[]{0.2, 0.4, 0.6, 0.8}) {
                state.curveFit.add(demand, demand, 3600.0);
            }
            loop = made(tuning, state);
            loop.learnOffsetAndSlope(0.5, 0.5, 3600.0);
            assertClose(0.125, state.slopeTrim, "regressionen");
        }

        @Test
        @DisplayName("Med känd solterm lär kurvan i solen, men deltat säger att solen stänger")
        void theDeltaKeepsTheLightGate() {
            HeatingController loop = gateLoop();
            loop.tuning.learnSunTerm = true;
            loop.state.sunTerm = taughtSunTerm();
            loop.state.secondsSinceSun = 0.0;

            loop.learn(inputs(), DT, 0.5, 21.0, 45.0, 50.0);

            LearnerStatus curve = loop.out.learning.get(LEARN_CURVE);
            assertTrue(curve.learning());
            assertEquals("sun_off", curve.why());
            LearnerStatus delta = loop.out.learning.get(Model.LEARN_DELTA);
            assertNotNull(delta, "deltat ska säga varför det står still");
            assertFalse(delta.learning());
            assertEquals("sun", delta.why());
        }
    }

    @Nested
    @Tag("python")
    class SameAsPython {

        static Tuning tuning(String cell) {
            return Model.tuningFromDict(dict(cell));
        }

        static Map<String, Object> stateFields(LearnedState state, String... names) {
            Map<String, Object> fields = new LinkedHashMap<>();
            for (String name : names) {
                Object value = switch (name) {
                    case "cold_after" -> state.coldAfter;
                    case "seconds_cold" -> state.secondsCold;
                    case "seconds_since_sweep" -> state.secondsSinceSweep;
                    case "seconds_since_coast" -> state.secondsSinceCoast;
                    case "seconds_since_shortfall" -> state.secondsSinceShortfall;
                    case "seconds_since_off" -> state.secondsSinceOff;
                    case "seconds_since_override" -> state.secondsSinceOverride;
                    case "seconds_since_failsafe" -> state.secondsSinceFailsafe;
                    case "seconds_since_sun" -> state.secondsSinceSun;
                    case "seconds_over_target" -> state.secondsOverTarget;
                    case "seconds_since_target_change" -> state.secondsSinceTargetChange;
                    case "balance_shift" -> state.balanceShift;
                    case "slope_trim" -> state.slopeTrim;
                    case "learn_hours" -> state.learnHours;
                    case "seconds_offset_saturated" -> state.secondsOffsetSaturated;
                    case "seconds_warm" -> state.secondsWarm;
                    default -> throw new IllegalArgumentException("Unknown state field: " + name);
                };
                fields.put(name, value);
            }
            return fields;
        }

        @ParameterizedTest
        @CsvFileSource(resources = "/fell_short.csv", delimiter = ';', numLinesToSkip = 1, nullValues = "",
                ignoreLeadingAndTrailingWhitespace = false, maxCharsPerColumn = 65536)
        @DisplayName("Känner igen när värmekällan inte räcker")
        void sameFellShort(String name, String tuningCell, String mode, String flowSetpoint, String flow,
                           String position, String statePosition, String cap, String expected) {
            Tuning tuning = tuning(tuningCell);
            LearnedState state = new LearnedState();
            state.position = number(statePosition);
            HeatingController loop = made(tuning, state);
            ControlInputs input = inputs(DT, number(flow), -5.0, number(position));

            boolean got = cap == null
                    ? loop.fellShort(mode, input, number(flowSetpoint))
                    : loop.fellShort(mode, input, number(flowSetpoint), number(cap));

            assertEquals(bool(expected), got, name);
        }

        @ParameterizedTest
        @CsvFileSource(resources = "/warming.csv", delimiter = ';', numLinesToSkip = 1, nullValues = "",
                ignoreLeadingAndTrailingWhitespace = false, maxCharsPerColumn = 65536)
        @DisplayName("Känner igen när huset fortfarande blir varmare")
        void sameWarming(String name, String indoor, String indoorSlow, String indoorSeconds,
                         String indoorSlowSeconds, String warmingRate, String expected) {
            Tuning tuning = new Tuning();
            tuning.indoorFilterSeconds = required(indoorSeconds);
            tuning.indoorSlowFilterSeconds = required(indoorSlowSeconds);
            tuning.learnTargetWarming = required(warmingRate);

            assertEquals(bool(expected), made(tuning).warming(number(indoor), number(indoorSlow)), name);
        }

        @ParameterizedTest
        @CsvFileSource(resources = "/cold_until_target.csv", delimiter = ';', numLinesToSkip = 1, nullValues = "",
                ignoreLeadingAndTrailingWhitespace = false, maxCharsPerColumn = 65536)
        @DisplayName("Håller klockan för det kalla huset")
        void sameColdUntilTarget(String name, String tuningCell, String stateBefore, String mode,
                                 String sweeping, String dt, String indoor, String indoorSlow,
                                 String flowSetpoint, String cap, String flow, String position, String stateAfter) {
            Tuning tuning = tuning(tuningCell);
            LearnedState state = LearnedState.fromDict(dict(stateBefore), tuning);
            HeatingController loop = made(tuning, state);
            ControlInputs input = inputs(required(dt), number(flow), -5.0, number(position));
            input.sweeping = bool(sweeping);
            ControlOutput out = new ControlOutput();
            out.flowSetpoint = number(flowSetpoint);
            out.coldBoilerCap = number(cap);

            loop.coldUntilTarget(mode, input, number(indoor), number(indoorSlow), required(dt), out);

            assertSameDict(dict(stateAfter), stateFields(state, "cold_after", "seconds_cold",
                    "seconds_since_sweep", "seconds_since_coast", "seconds_since_shortfall", "seconds_since_off"),
                    1e-9, name);
        }

        @ParameterizedTest
        @CsvFileSource(resources = "/evidence_gate.csv", delimiter = ';', numLinesToSkip = 1, nullValues = "",
                ignoreLeadingAndTrailingWhitespace = false, maxCharsPerColumn = 65536)
        @DisplayName("Stänger den första grind som saknar belägg")
        void sameEvidenceGate(String name, String tuningCell, String stateCell, String sunTermCell,
                              String sunHeat, String partial, String dt, String demand, String indoorSlow,
                              String flowSetpoint, String position, String flow, String outdoor,
                              String override, String sweeping, String sunRule, String why, String left,
                              String gatesOpen, String mayLearn) {
            Tuning tuning = tuning(tuningCell);
            LearnedState state = LearnedState.fromDict(dict(stateCell), tuning);
            state.sunTerm = SunTerm.fromDict(dict(sunTermCell), tuning.sunTermHorizonSeconds);
            state.sunHeat = new Ewma(tuning.sunHeatSeconds, number(sunHeat));
            HeatingController loop = made(tuning, state);
            ControlInputs input = inputs(required(dt), number(flow), number(outdoor), number(position));
            input.overrideActive = bool(override);
            input.sweeping = bool(sweeping);
            if (bool(partial)) {
                loop.out.indoorReadings.add(new FusedSensor("rum", ROLE_ROOM, 21.0, null, 1.0));
            }

            Gate got = loop.evidenceGate(input, required(dt), required(demand), number(indoorSlow),
                    required(flowSetpoint), required(position), sunRule);

            assertNotNull(got, name + ": evidenceGate svarade null");
            assertEquals(why == null ? "" : why, got.why(), name + ": why");
            assertClose(number(left), got.left(), name + ": left");
            assertEquals(bool(gatesOpen), loop.evidenceGatesOpen(input, required(dt), required(demand),
                    number(indoorSlow), required(flowSetpoint), required(position)), name + ": gatesOpen");
            assertEquals(bool(mayLearn), loop.mayLearn(input, required(dt), required(demand),
                    number(indoorSlow), required(flowSetpoint), required(position)), name + ": mayLearn");
        }

        @ParameterizedTest
        @CsvFileSource(resources = "/raise_curve_at.csv", delimiter = ';', numLinesToSkip = 1, nullValues = "",
                ignoreLeadingAndTrailingWhitespace = false, maxCharsPerColumn = 65536)
        @DisplayName("Delar korrigeringen mellan balans och lutning")
        void sameRaiseCurveAt(String tuningCell, String balanceBefore, String slopeBefore, String outdoor,
                              String supply, String slopeToo, String balanceAfter, String slopeAfter) {
            Tuning tuning = tuning(tuningCell);
            LearnedState state = new LearnedState();
            state.balanceShift = required(balanceBefore);
            state.slopeTrim = required(slopeBefore);
            HeatingController loop = made(tuning, state);

            loop.raiseCurveAt(required(outdoor), required(supply), bool(slopeToo));

            assertClose(required(balanceAfter), state.balanceShift, "balance shift");
            assertClose(required(slopeAfter), state.slopeTrim, "slope trim");
        }

        @ParameterizedTest
        @CsvFileSource(resources = "/learn_offset_and_slope.csv", delimiter = ';', numLinesToSkip = 1,
                nullValues = "", ignoreLeadingAndTrailingWhitespace = false, maxCharsPerColumn = 65536)
        @DisplayName("Lär balans och lutning ur regressionerna")
        void sameLearnOffsetAndSlope(String name, String tuningCell, String curveBefore, String levelBefore,
                                     String demand, String error, String dt, String balanceShift, String slopeTrim,
                                     String curveAfter, String levelAfter) {
            Tuning tuning = tuning(tuningCell);
            LearnedState state = new LearnedState();
            state.curveFit = Regression.fromDict(dict(curveBefore), tuning.learnHorizonSeconds);
            state.levelFit = Regression.fromDict(dict(levelBefore), tuning.learnLevelHorizonSeconds);
            HeatingController loop = made(tuning, state);

            loop.learnOffsetAndSlope(required(demand), required(error), required(dt));

            assertClose(required(balanceShift), state.balanceShift, name + ": balance shift");
            assertClose(required(slopeTrim), state.slopeTrim, name + ": slope trim");
            assertSameDict(dict(curveAfter), state.curveFit.asDict(), 1e-6, name + ": curve fit");
            assertSameDict(dict(levelAfter), state.levelFit.asDict(), 1e-6, name + ": level fit");
        }

        @ParameterizedTest
        @CsvFileSource(resources = "/learn_from_saturated_offset.csv", delimiter = ';', numLinesToSkip = 1,
                nullValues = "", ignoreLeadingAndTrailingWhitespace = false, maxCharsPerColumn = 65536)
        @DisplayName("Lär lutningen när balansen stått i stopp")
        void sameLearnFromSaturatedOffset(String name, String tuningCell, String stateBefore, String error,
                                          String dt, String slopeTrim, String secondsSaturated) {
            Tuning tuning = tuning(tuningCell);
            LearnedState state = LearnedState.fromDict(dict(stateBefore), tuning);
            HeatingController loop = made(tuning, state);

            loop.learnFromSaturatedOffset(required(error), required(dt));

            assertClose(required(slopeTrim), state.slopeTrim, name + ": slope trim");
            assertClose(required(secondsSaturated), state.secondsOffsetSaturated, name + ": seconds saturated");
        }

        @ParameterizedTest
        @CsvFileSource(resources = "/table_status.csv", delimiter = ';', numLinesToSkip = 1, nullValues = "",
                ignoreLeadingAndTrailingWhitespace = false, maxCharsPerColumn = 65536)
        @DisplayName("Rapporterar varför tabellen får eller inte får styra")
        void sameTableStatus(String name, String tuningCell, String fitState, String expectedStatus,
                             String expectedSteers) {
            Tuning tuning = tuning(tuningCell);
            HeatingController loop = made(tuning);
            if (!"none".equals(fitState)) {
                loop.tableFit = table(bool(fitState));
            }

            assertEquals(expectedStatus, loop.tableStatus(), name + ": status");
            assertEquals(bool(expectedSteers), loop.tableSteers(), name + ": steers");
        }

        @ParameterizedTest
        @CsvFileSource(resources = "/learn.csv", delimiter = ';', numLinesToSkip = 1, nullValues = "",
                ignoreLeadingAndTrailingWhitespace = false, maxCharsPerColumn = 65536)
        @DisplayName("Samordnar grindar, solterm och kurvlärning")
        void sameLearn(String name, String tuningCell, String stateBefore, String stateAfter,
                       String sunTermBefore, String sunTermAfter, String sunHeatBefore, String sunHeatAfter,
                       String sunny, String tableFit, String dt, String demand, String indoorSlow,
                       String flowSetpoint, String position, String flow, String outdoor, String learnHoursBefore,
                       String curveLearning, String curveWhy, String curveValue, String sunLearning, String sunWhy,
                       String sunValue, String balanceShift, String slopeTrim, String learnHoursAfter,
                       String curveFitBefore, String curveFitAfter, String levelFitBefore, String levelFitAfter) {
            Tuning tuning = tuning(tuningCell);
            LearnedState state = LearnedState.fromDict(dict(stateBefore), tuning);
            state.sunTerm = SunTerm.fromDict(dict(sunTermBefore), tuning.sunTermHorizonSeconds);
            state.sunHeat = new Ewma(tuning.sunHeatSeconds, number(sunHeatBefore));
            state.curveFit = Regression.fromDict(dict(curveFitBefore), tuning.learnHorizonSeconds);
            state.levelFit = Regression.fromDict(dict(levelFitBefore), tuning.learnLevelHorizonSeconds);
            HeatingController loop = made(tuning, state);
            assertEquals(bool(sunny), number(sunHeatBefore) != null, name + ": sunny input");
            assertClose(required(learnHoursBefore), state.learnHours, name + ": learn hours before");
            if ("steers".equals(tableFit)) {
                loop.tableFit = table(true);
            }
            ControlInputs input = inputs(required(dt), number(flow), number(outdoor), number(position));
            ControlOutput out = new ControlOutput();
            loop.out = out;

            loop.learn(input, required(dt), required(demand), number(indoorSlow),
                    required(flowSetpoint), required(position));

            LearnerStatus curve = out.learning.get(LEARN_CURVE);
            assertNotNull(curve, name + ": curve status");
            assertEquals(bool(curveLearning), curve.learning(), name + ": curve learning");
            assertEquals(curveWhy == null ? "" : curveWhy, curve.why(), name + ": curve why");
            assertClose(number(curveValue), curve.number(), name + ": curve value");
            LearnerStatus sun = out.learning.get(LEARN_SUN);
            assertNotNull(sun, name + ": sun status");
            assertEquals(bool(sunLearning), sun.learning(), name + ": sun learning");
            assertEquals(sunWhy == null ? "" : sunWhy, sun.why(), name + ": sun why");
            assertClose(number(sunValue), sun.number(), name + ": sun value");
            assertClose(required(balanceShift), state.balanceShift, name + ": balance shift");
            assertClose(required(slopeTrim), state.slopeTrim, name + ": slope trim");
            assertClose(required(learnHoursAfter), state.learnHours, name + ": learn hours");
            assertClose(number(sunHeatAfter), state.sunHeat.value(), name + ": sun heat");
            assertSameDict(dict(sunTermAfter), state.sunTerm.asDict(), 1e-6, name + ": sun term");
            assertSameDict(dict(curveFitAfter), state.curveFit.asDict(), 1e-6, name + ": curve fit");
            assertSameDict(dict(levelFitAfter), state.levelFit.asDict(), 1e-6, name + ": level fit");
            assertSameDict(dict(stateAfter), stateFields(state,
                    "cold_after", "seconds_since_override", "seconds_since_coast", "seconds_since_sweep",
                    "seconds_since_shortfall", "seconds_since_off", "seconds_since_failsafe", "seconds_since_sun",
                    "seconds_over_target", "seconds_since_target_change", "balance_shift", "slope_trim",
                    "learn_hours", "seconds_offset_saturated", "seconds_warm"), 1e-6, name + ": state");
        }
    }
}