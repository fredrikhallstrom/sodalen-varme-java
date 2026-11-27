package se.sodalen.heating.house;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static se.sodalen.heating.house.Model.EMERGENCY_FLOW;
import static se.sodalen.heating.house.Model.EMERGENCY_OFF;
import static se.sodalen.heating.house.Model.EMERGENCY_VALVE;
import static se.sodalen.heating.house.Model.LEARN_VALVE_MAP;
import static se.sodalen.heating.house.Model.MODES_STOPPED;
import static se.sodalen.heating.house.Model.MODE_COAST;
import static se.sodalen.heating.house.Model.MODE_EMERGENCY;
import static se.sodalen.heating.house.Model.MODE_FAILSAFE;
import static se.sodalen.heating.house.Model.MODE_HEATING;
import static se.sodalen.heating.house.Model.MODE_HOLD;
import static se.sodalen.heating.house.Model.MODE_OFF;
import static se.sodalen.heating.house.Model.MODE_SUMMER;
import static se.sodalen.heating.house.Model.MODE_WARM;
import static se.sodalen.heating.house.Stored.assertClose;
import static se.sodalen.heating.house.Stored.bool;
import static se.sodalen.heating.house.Stored.dict;
import static se.sodalen.heating.house.Stored.number;
import static se.sodalen.heating.house.Stored.numbers;
import static se.sodalen.heating.house.Stored.required;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvFileSource;
import se.sodalen.heating.valve.ValveMap;

/**
 * The inner loop and the valve command: the mode the inner loop runs in,
 * the valve's gain where it stands, where the loop starts after a stop, the
 * wait for the water, the valve map as feedforward and as a shadow, the
 * PID with its cap, and what of it is sent to the valve.
 *
 * <p>Python: controller.py (_shadow_valve_map, _feed_forward, _inner_mode,
 * _inner_loop, _valve_gain, _resume_position, _command),
 * tests/test_valvemap.py (TestTheStartAfterAStop, TestWaitingForTheWater,
 * TestFeedforward, TestTheLoopsGainFromTheMap, TestTheGainRisesSlowly,
 * TestItOnlyWatches, TestShadowScore), tests/test_controller.py
 * (TestStoppedIsOneIdea) and tests/test_emergency.py (TestFixedSupply,
 * TestFixedValve). There most of them go through step(); here the methods
 * are called one at a time, since step() comes in step 20. Where a Python
 * test needs several cycles, {@link #cycle} runs the part of step() these
 * methods make up, on a setpoint the test gives instead of the curve's.
 */
class InnerLoopTest {

    static final double DT = 30.0;

    static HeatingController made(Tuning tuning, LearnedState state, ValveMap valve) {
        HeatingController loop = new HeatingController(tuning, state, null, null, valve, null);
        loop.out = new ControlOutput();
        return loop;
    }

    static HeatingController made(LearnedState state, ValveMap valve) {
        return made(new Tuning(), state, valve);
    }

    static HeatingController made() {
        return made(new LearnedState(), null);
    }

    /** running(): the learned state of a loop that is regulating, nothing to reseed. */
    static LearnedState running() {
        LearnedState state = new LearnedState();
        state.needsReseed = false;
        state.position = 30.0;
        return state;
    }

    static LearnedState gained(double processGain) {
        LearnedState state = new LearnedState();
        state.processGain = processGain;
        return state;
    }

    static ControlInputs inputs(Double flow, Double ret, Double boiler, Double position) {
        ControlInputs inputs = new ControlInputs(DT);
        inputs.flow = flow;
        inputs.ret = ret;
        inputs.boiler = boiler;
        inputs.position = position;
        return inputs;
    }

    /** innerLoop, and a clear failure rather than a NullPointerException while it is not written. */
    static Inner inner(HeatingController loop, ControlInputs inputs, String mode, double setpoint, double dt,
                       Double cap) {
        Inner got = loop.innerLoop(inputs, mode, setpoint, dt, cap);
        assertNotNull(got, "innerLoop gave no answer");
        return got;
    }

    static Inner inner(HeatingController loop, ControlInputs inputs, String mode, double setpoint) {
        return inner(loop, inputs, mode, setpoint, DT, null);
    }

    /** One cycle of the inner part: what innerLoop said and what command sent (null: nothing). */
    record Turn(Inner inner, Double command) {
    }

    /**
     * The inner part of step(), in its order: the supply sensor's clock (the
     * one _timers keeps), the inner mode, the loop, the shadow map, the
     * command. A new out each cycle, as step() makes one. Without the
     * command, state.position stays null and every cycle is a restart.
     */
    static Turn cycle(HeatingController loop, ControlInputs inputs, String mode, double setpoint) {
        ControlOutput out = new ControlOutput();
        loop.out = out;
        if (inputs.flow == null) {
            loop.state.secondsWithoutFlow += inputs.dt;
        } else {
            loop.state.secondsWithoutFlow = 0.0;
        }
        String emergency = MODE_EMERGENCY.equals(mode) ? inputs.emergency : EMERGENCY_OFF;
        String innerMode = loop.innerMode(inputs, mode, emergency);
        Inner got = inner(loop, inputs, innerMode, setpoint, inputs.dt, null);
        loop.shadowValveMap(inputs, mode, setpoint, inputs.dt, out);
        Double command = loop.command(got.position(), inputs.position, inputs.dt, out);
        return new Turn(got, command);
    }

    static Turn heating(HeatingController loop, ControlInputs inputs, double setpoint) {
        return cycle(loop, inputs, MODE_HEATING, setpoint);
    }

    static final List<String> ALL_MODES = List.of(MODE_OFF, MODE_SUMMER, MODE_WARM, MODE_HEATING, MODE_HOLD,
            MODE_FAILSAFE, MODE_COAST);

    /** _inner_mode: itself, except a fixed supply, which is an ordinary loop on that setpoint. */
    @Nested
    class TheInnerMode {

        HeatingController loop(double secondsWithoutFlow) {
            HeatingController loop = made();
            loop.state.secondsWithoutFlow = secondsWithoutFlow;
            return loop;
        }

        @Test
        void everyModeButEmergencyIsItself() {
            for (String mode : ALL_MODES) {
                for (Double flow : Arrays.asList(40.0, null)) {
                    for (String emergency : List.of(EMERGENCY_OFF, EMERGENCY_VALVE, EMERGENCY_FLOW)) {
                        assertEquals(mode, loop(1e6).innerMode(inputs(flow, 30.0, null, 30.0), mode, emergency),
                                mode + ", flow " + flow + ", emergency '" + emergency + "'");
                    }
                }
            }
        }

        /** A fixed valve needs no sensor: MODE_EMERGENCY with or without a supply reading. */
        @Test
        void aFixedValveIsEmergency() {
            assertEquals(MODE_EMERGENCY, loop(0.0).innerMode(inputs(40.0, 30.0, null, 30.0), MODE_EMERGENCY,
                    EMERGENCY_VALVE));
            assertEquals(MODE_EMERGENCY, loop(1e6).innerMode(inputs(null, null, null, null), MODE_EMERGENCY,
                    EMERGENCY_VALVE), "long without a supply reading");
        }

        @Test
        void aFixedSupplyWithAReadingIsHeating() {
            assertEquals(MODE_HEATING, loop(0.0).innerMode(inputs(40.0, 30.0, null, 30.0), MODE_EMERGENCY,
                    EMERGENCY_FLOW));
        }

        /** Only the fixed valve stands outside the loop: emergency of no known kind is a loop too. */
        @Test
        void anythingButTheFixedValveIsALoop() {
            assertEquals(MODE_HEATING, loop(0.0).innerMode(inputs(40.0, 30.0, null, 30.0), MODE_EMERGENCY,
                    EMERGENCY_OFF));
        }

        @Test
        void aFixedSupplyWithoutAReadingHolds() {
            assertEquals(MODE_HOLD, loop(30.0).innerMode(inputs(null, 30.0, null, 30.0), MODE_EMERGENCY,
                    EMERGENCY_FLOW));
        }

        /** failsafe_after_seconds is 600: at it the failsafe, a second before still the hold (>=). */
        @Test
        void exactlyAtTheFailsafeTimeItGoesToTheFailsafe() {
            ControlInputs none = inputs(null, 30.0, null, 30.0);
            assertEquals(MODE_HOLD, loop(599.0).innerMode(none, MODE_EMERGENCY, EMERGENCY_FLOW), "599 s");
            assertEquals(MODE_FAILSAFE, loop(600.0).innerMode(none, MODE_EMERGENCY, EMERGENCY_FLOW), "600 s");
            assertEquals(MODE_FAILSAFE, loop(5000.0).innerMode(none, MODE_EMERGENCY, EMERGENCY_FLOW), "later");
        }

        @Test
        void theFailsafeTimeIsTheTunings() {
            HeatingController loop = loop(100.0);
            loop.tuning.failsafeAfterSeconds = 90.0;
            assertEquals(MODE_FAILSAFE, loop.innerMode(inputs(null, 30.0, null, 30.0), MODE_EMERGENCY,
                    EMERGENCY_FLOW));
        }
    }

    /** _valve_gain: K of supply per percent of travel, from the map when it can say. */
    @Nested
    class TheValveGain {

        HeatingController loop(ValveMap valve, Double statePosition) {
            LearnedState state = gained(0.05);
            state.position = statePosition;
            return made(state, valve);
        }

        @Test
        void theMapWhenItCan() {
            Double expected = Valves.dagens().gainAt(35.0, 50.0);
            assertNotNull(expected, "the map knows 35 %");
            assertClose(expected, loop(Valves.dagens(), 35.0).valveGain(inputs(40.0, 30.0, 80.0, 35.0)), "gain");
        }

        /** Where the loop last sent it, not where the valve says it is: after a stop the report is still at shut. */
        @Test
        void whereTheLoopSentItBeforeWhereItSaysItIs() {
            ValveMap valve = Valves.dagens();
            Double sent = valve.gainAt(35.0, 50.0);
            Double reported = valve.gainAt(12.0, 50.0);
            assertNotEquals(sent, reported, "the two places differ on this map");
            assertClose(sent, loop(Valves.dagens(), 35.0).valveGain(inputs(40.0, 30.0, 80.0, 12.0)), "gain");
        }

        @Test
        void whereItSaysItIsWhenNothingWasSent() {
            Double reported = Valves.dagens().gainAt(12.0, 50.0);
            assertClose(reported, loop(Valves.dagens(), null).valveGain(inputs(40.0, 30.0, 80.0, 12.0)), "gain");
        }

        @Test
        void withoutAPositionAnywhereTheLearnedGain() {
            assertEquals(0.05, loop(Valves.dagens(), null).valveGain(inputs(40.0, 30.0, 80.0, null)), 0.0);
        }

        @Test
        void withoutABoilerOrAReturnTheLearnedGain() {
            assertEquals(0.05, loop(Valves.dagens(), 35.0).valveGain(inputs(40.0, 30.0, null, 35.0)), 0.0,
                    "no boiler");
            assertEquals(0.05, loop(Valves.dagens(), 35.0).valveGain(inputs(40.0, null, 80.0, 35.0)), 0.0,
                    "no return");
        }

        @Test
        void whereTheMapHasNotBeenTheLearnedGain() {
            assertEquals(0.05, loop(Valves.hog(), 35.0).valveGain(inputs(40.0, 30.0, 80.0, 35.0)), 0.0);
        }

        /** 10 K of lift is under the map's min_lift of 15: it says nothing. */
        @Test
        void aColdBoilerTheLearnedGain() {
            assertEquals(0.05, loop(Valves.dagens(), 35.0).valveGain(inputs(40.0, 30.0, 40.0, 35.0)), 0.0);
        }

        @Test
        void switchedOffTheLearnedGain() {
            HeatingController loop = loop(Valves.dagens(), 35.0);
            loop.tuning.valveMapGain = false;
            assertEquals(0.05, loop.valveGain(inputs(40.0, 30.0, 80.0, 35.0)), 0.0);
        }
    }

    /** _resume_position: where the loop starts when it has no integral to trust. TestTheStartAfterAStop. */
    @Nested
    class TheResumePosition {

        /** test_the_map_says_where_to_start */
        @Test
        void theMapSaysWhereToStart() {
            Double expected = Valves.mattprior().positionFor(38.6, 23.3, 85.3);
            assertNotNull(expected);
            HeatingController loop = made(gained(0.16), Valves.mattprior());
            assertClose(expected, loop.resumePosition(inputs(23.6, 23.3, 85.3, 0.0), 38.6), "start");
        }

        /** test_without_the_map_the_gain_is_used_but_never_past_half: (38.6 - 23.3) / 0.16 is 95.6. */
        @Test
        void withoutTheMapTheGainIsUsedButNeverPastHalf() {
            HeatingController loop = made(gained(0.16), null);
            assertEquals(50.0, loop.resumePosition(inputs(23.6, 23.3, null, 0.0), 38.6), 0.0);
        }

        /** test_a_small_rise_by_the_gain_is_left_as_it_is: 8 K at 0.4 K per percent. */
        @Test
        void aSmallRiseByTheGainIsLeftAsItIs() {
            HeatingController loop = made(gained(0.4), null);
            assertEquals(20.0, loop.resumePosition(inputs(25.0, 25.0, null, 0.0), 33.0), 1e-9);
        }

        @Test
        void theCeilingIsTheTunings() {
            HeatingController loop = made(gained(0.4), null);
            loop.tuning.resumePositionMax = 30.0;
            assertEquals(30.0, loop.resumePosition(inputs(25.0, 25.0, null, 0.0), 40.0), 0.0);
        }

        @Test
        void aSetpointUnderTheReturnStartsShut() {
            HeatingController loop = made(gained(0.4), null);
            assertEquals(0.0, loop.resumePosition(inputs(25.0, 25.0, null, 30.0), 20.0), 0.0);
        }

        /** test_a_running_loop_keeps_its_own_position */
        @Test
        void aRunningLoopKeepsItsOwnPosition() {
            HeatingController loop = made(running(), Valves.mattprior());
            assertEquals(27.0, loop.resumePosition(inputs(40.0, 33.0, 78.0, 27.0), 41.0), 0.0);
        }

        @Test
        void theReportIsKeptWithinTheTravel() {
            assertEquals(100.0, made(running(), null).resumePosition(inputs(40.0, 33.0, 78.0, 120.0), 41.0), 0.0);
            assertEquals(0.0, made(running(), null).resumePosition(inputs(40.0, 33.0, 78.0, -5.0), 41.0), 0.0);
        }

        /** A gain of 0.05 or less is no gain to divide by (> 0.05): the report then, even after a stop. */
        @Test
        void aGainOfAtMostFiveHundredthsIsNotUsed() {
            assertEquals(17.0, made(gained(0.05), null).resumePosition(inputs(25.0, 25.0, null, 17.0), 33.0),
                    0.0, "0.05");
            assertEquals(50.0, made(gained(0.0501), null).resumePosition(inputs(25.0, 25.0, null, 17.0), 33.0),
                    0.0, "0.0501: 8 K / 0.0501, past half");
        }

        @Test
        void withoutTheMapOrAReturnTheReportAfterAStopToo() {
            assertEquals(17.0, made(gained(0.4), null).resumePosition(inputs(25.0, null, 80.0, 17.0), 33.0), 0.0);
            assertEquals(100.0, made(gained(0.4), null).resumePosition(inputs(25.0, null, 80.0, 130.0), 33.0),
                    0.0, "within the travel");
        }

        @Test
        void withNothingAtAllShut() {
            assertEquals(0.0, made(gained(0.4), null).resumePosition(inputs(25.0, null, null, null), 33.0), 0.0);
        }

        @Test
        void aRunningLoopWithoutAReportAsksTheMap() {
            Double expected = Valves.mattprior().positionFor(38.6, 23.3, 85.3);
            HeatingController loop = made(running(), Valves.mattprior());
            assertClose(expected, loop.resumePosition(inputs(23.6, 23.3, 85.3, null), 38.6), "start");
        }
    }

    /** _feed_forward: the integral moved by the change in what the map says. TestFeedforward. */
    @Nested
    class TheFeedForward {

        HeatingController loop(double gain, double step) {
            Tuning tuning = new Tuning();
            tuning.valveFeedforwardGain = gain;
            tuning.valveFeedforwardStep = step;
            HeatingController loop = made(tuning, running(), Valves.prior());
            loop.state.integral = 10.0;
            return loop;
        }

        /** On the prior line share = position / 100: the position for 40 is 1000 / (boiler - 30). */
        Double mapped(double boiler) {
            return Valves.prior().positionFor(40.0, 30.0, boiler);
        }

        @Test
        void theFirstAnswerIsOnlyRemembered() {
            HeatingController loop = loop(1.0, 5.0);
            loop.feedForward(inputs(40.0, 30.0, 70.0, 30.0), 40.0);
            assertEquals(10.0, loop.state.integral, 0.0, "integral");
            assertClose(mapped(70.0), loop.state.lastFeedforward, "last_feedforward");
        }

        /** test_by_what_the_map_says, on its own */
        @Test
        void byWhatTheMapSays() {
            HeatingController loop = loop(1.0, 5.0);
            loop.state.lastFeedforward = mapped(70.0);
            loop.feedForward(inputs(40.0, 30.0, 73.0, 30.0), 40.0);
            assertClose(10.0 + mapped(73.0) - mapped(70.0), loop.state.integral, "integral");
            assertClose(mapped(73.0), loop.state.lastFeedforward, "last_feedforward");
        }

        @Test
        void timesTheGain() {
            HeatingController loop = loop(2.0, 5.0);
            loop.state.lastFeedforward = mapped(70.0);
            loop.feedForward(inputs(40.0, 30.0, 73.0, 30.0), 40.0);
            assertClose(10.0 + 2.0 * (mapped(73.0) - mapped(70.0)), loop.state.integral, "integral");
        }

        /** 25 % at 70, 16.7 % at 90: the step is held to valve_feedforward_step, either way. */
        @Test
        void aJumpIsLimitedToTheStepEitherWay() {
            HeatingController closing = loop(1.0, 5.0);
            closing.state.lastFeedforward = mapped(50.0);
            closing.feedForward(inputs(40.0, 30.0, 90.0, 30.0), 40.0);
            assertEquals(5.0, closing.state.integral, 1e-12, "closing");
            assertClose(mapped(90.0), closing.state.lastFeedforward, "remembers the whole answer");

            HeatingController opening = loop(1.0, 1.0);
            opening.state.lastFeedforward = mapped(90.0);
            opening.feedForward(inputs(40.0, 30.0, 50.0, 30.0), 40.0);
            assertEquals(11.0, opening.state.integral, 1e-12, "opening, a step of 1");
        }

        /** test_without_a_boiler_reading_nothing_is_fed_forward: and the next answer starts afresh. */
        @Test
        void withoutAnAnswerNothingAndNoStepAcrossTheGap() {
            HeatingController loop = loop(1.0, 5.0);
            loop.state.lastFeedforward = mapped(70.0);
            loop.feedForward(inputs(40.0, 30.0, null, 30.0), 40.0);
            assertEquals(10.0, loop.state.integral, 0.0, "integral");
            assertNull(loop.state.lastFeedforward, "forgotten");
            loop.feedForward(inputs(40.0, 30.0, 80.0, 30.0), 40.0);
            assertEquals(10.0, loop.state.integral, 0.0, "no step from the gap");
        }

        @Test
        void switchedOffItAsksNothing() {
            for (double gain : new double[] {0.0, -1.0}) {
                HeatingController loop = loop(gain, 5.0);
                loop.state.lastFeedforward = mapped(70.0);
                loop.feedForward(inputs(40.0, 30.0, 80.0, 30.0), 40.0);
                assertEquals(10.0, loop.state.integral, 0.0, "gain " + gain);
                assertNull(loop.state.lastFeedforward, "gain " + gain);
            }
        }

        /** test_on_by_default */
        @Test
        void onByDefault() {
            assertEquals(1.0, new Tuning().valveFeedforwardGain, 0.0);
            assertEquals(5.0, new Tuning().valveFeedforwardStep, 0.0);
        }

        // --- TestFeedforward ----------------------------------------------------------------------

        HeatingController forward(double gain) {
            Tuning tuning = new Tuning();
            tuning.valveFeedforwardGain = gain;
            HeatingController loop = made(tuning, running(), Valves.prior());
            loop.state.integral = 30.0;
            return loop;
        }

        /**
         * The supply on its setpoint of 40, so only the feedforward moves the integral. It starts
         * at the valve's 30 %: an integral at nought cannot close any further.
         */
        Turn boiler(HeatingController loop, Double boiler) {
            return heating(loop, inputs(40.0, 30.0, boiler, 30.0), 40.0);
        }

        HeatingController forwardAt(double gain, double boiler) {
            HeatingController loop = forward(gain);
            for (int i = 0; i < 3; i++) {
                boiler(loop, boiler);
            }
            return loop;
        }

        /** TestFeedforward.test_a_warmer_boiler_closes_the_valve_in_the_same_cycle */
        @Test
        void aWarmerBoilerClosesTheValveInTheSameCycle() {
            HeatingController warmer = forwardAt(1.0, 70.0);
            HeatingController steady = forwardAt(1.0, 70.0);
            boiler(warmer, 80.0);
            boiler(steady, 70.0);
            double moved = warmer.state.position - steady.state.position;
            assertTrue(moved < -2.0, "closed with the boiler, not after the supply: " + moved);
        }

        /** TestFeedforward.test_by_what_the_map_says */
        @Test
        void byWhatTheMapSaysInACycle() {
            HeatingController loop = forwardAt(1.0, 70.0);
            ValveMap valve = Valves.prior();
            double expected = valve.positionFor(40.0, 30.0, 73.0) - valve.positionFor(40.0, 30.0, 70.0);
            double before = loop.state.integral;
            boiler(loop, 73.0);
            assertEquals(expected, loop.state.integral - before, 0.5);
        }

        /** TestFeedforward.test_switched_off_it_waits_for_the_supply_as_before */
        @Test
        void switchedOffItWaitsForTheSupplyAsBefore() {
            HeatingController warmer = forwardAt(0.0, 70.0);
            HeatingController steady = forwardAt(0.0, 70.0);
            boiler(warmer, 80.0);
            boiler(steady, 70.0);
            assertEquals(steady.state.position, warmer.state.position, 0.5);
        }

        /** TestFeedforward.test_a_jump_is_limited_to_five_percent_a_cycle */
        @Test
        void aJumpIsLimitedToFivePercentACycle() {
            HeatingController loop = forwardAt(1.0, 50.0);
            ValveMap valve = Valves.prior();
            double wanted = valve.positionFor(40.0, 30.0, 90.0) - valve.positionFor(40.0, 30.0, 50.0);
            assertTrue(wanted < -10.0, "a jump the map would follow whole");
            double before = loop.state.integral;
            boiler(loop, 90.0);
            assertEquals(-5.0, loop.state.integral - before, 1.0);
        }

        /** TestFeedforward.test_without_a_boiler_reading_nothing_is_fed_forward */
        @Test
        void withoutABoilerReadingNothingIsFedForward() {
            HeatingController loop = forwardAt(1.0, 70.0);
            boiler(loop, null);
            double before = loop.state.integral;
            boiler(loop, 80.0);
            assertEquals(0.0, loop.state.integral - before, 0.5, "no step from a gap");
        }
    }

    /** _shadow_valve_map: the map learns every cycle, is asked only while heating and scored when settled. */
    @Nested
    class TheShadowValveMap {

        ControlOutput shadow(HeatingController loop, ControlInputs inputs, String mode, double setpoint) {
            ControlOutput out = new ControlOutput();
            loop.out = out;
            loop.shadowValveMap(inputs, mode, setpoint, inputs.dt, out);
            return out;
        }

        @Test
        void withEverythingItLearns() {
            ControlOutput out = shadow(made(running(), null), inputs(40.0, 30.0, 75.0, 30.0), MODE_HEATING, 40.0);
            assertEquals(new LearnerStatus(true, "", null), out.learning.get(LEARN_VALVE_MAP));
        }

        @Test
        void withAnythingMissingItSaysNoData() {
            List<ControlInputs> missing = List.of(inputs(40.0, 30.0, 75.0, null), inputs(null, 30.0, 75.0, 30.0),
                    inputs(40.0, null, 75.0, 30.0), inputs(40.0, 30.0, null, 30.0));
            for (int i = 0; i < missing.size(); i++) {
                ControlOutput out = shadow(made(running(), null), missing.get(i), MODE_HEATING, 40.0);
                assertEquals(new LearnerStatus(false, "no_data", null), out.learning.get(LEARN_VALVE_MAP),
                        "missing " + List.of("position", "flow", "ret", "boiler").get(i));
            }
        }

        /** A shut valve in a warm stop is a reading too. */
        @Test
        void itLearnsInEveryMode() {
            HeatingController loop = made(running(), null);
            ValveMap same = new ValveMap();
            for (int i = 0; i < 30; i++) {
                shadow(loop, inputs(35.0, 25.0, 75.0, 20.0), MODE_WARM, 40.0);
                same.observe(20.0, 35.0, 25.0, 75.0, DT);
            }
            assertNotNull(same.share(4), "fifteen minutes still teach band 4");
            assertClose(same.share(4), loop.valveMap.share(4), "share at 20 %");
            assertEquals(same.weight(4), loop.valveMap.weight(4), 1e-9, "weight at 20 %");
        }

        /** TestItOnlyWatches.test_it_says_what_it_would_have_chosen */
        @Test
        void itSaysWhatItWouldHaveChosen() {
            HeatingController loop = made(running(), Valves.linjar());
            ControlOutput out = shadow(loop, inputs(40.0, 30.0, 75.0, 30.0), MODE_HEATING, 40.0);
            Double expected = loop.valveMap.positionFor(40.0, 30.0, 75.0);
            assertNotNull(expected, "the map can say");
            assertClose(expected, out.valveMapPosition, "valve_map_position");
        }

        @Test
        void itIsAskedOnlyWhileHeating() {
            for (String mode : List.of(MODE_OFF, MODE_SUMMER, MODE_WARM, MODE_HOLD, MODE_FAILSAFE, MODE_COAST,
                    MODE_EMERGENCY)) {
                ControlOutput out = shadow(made(running(), Valves.linjar()), inputs(40.0, 30.0, 75.0, 30.0), mode,
                        40.0);
                assertNull(out.valveMapPosition, mode);
                assertEquals(new LearnerStatus(true, "", null), out.learning.get(LEARN_VALVE_MAP),
                        mode + ": but it learns");
            }
        }

        @Test
        void aMapThatCannotSaySaysNothing() {
            ControlOutput out = shadow(made(running(), Valves.tom()), inputs(40.0, 30.0, 75.0, 30.0), MODE_HEATING,
                    40.0);
            assertNull(out.valveMapPosition);
        }

        /** Cycles at 30 % with the supply at flow; the map settles on the eleventh (300 s). */
        HeatingController held(int cycles, double flow, String mode) {
            HeatingController loop = made(running(), Valves.linjar());
            for (int i = 0; i < cycles; i++) {
                shadow(loop, inputs(flow, 30.0, 75.0, 30.0), mode, 40.0);
            }
            return loop;
        }

        @Test
        void itIsNotScoredBeforeTheValveHasSettled() {
            HeatingController loop = held(10, 40.0, MODE_HEATING);
            assertFalse(loop.valveMap.settled(), "ten cycles");
            assertEquals(0.0, loop.valveMap.shadowSeconds(), 0.0);
            assertNull(loop.valveMap.shadowError());
        }

        /** The gap between what it would have chosen and where the PID has the valve. */
        @Test
        void onceSettledOnTheSetpointItIsScored() {
            HeatingController loop = held(11, 40.0, MODE_HEATING);
            assertTrue(loop.valveMap.settled(), "eleven cycles");
            assertEquals(DT, loop.valveMap.shadowSeconds(), 1e-9, "one cycle scored");
            Double predicted = loop.valveMap.positionFor(40.0, 30.0, 75.0);
            assertNotNull(predicted);
            assertClose(Math.abs(predicted - 30.0), loop.valveMap.shadowError(), 1e-6, "shadow_error");
        }

        /** Within half a degree of the setpoint: 0.5 is within, 0.51 is not. */
        @Test
        void halfADegreeFromTheSetpointIsStillOnIt() {
            assertEquals(DT, held(11, 40.5, MODE_HEATING).valveMap.shadowSeconds(), 1e-9, "0.5 over");
            assertEquals(DT, held(11, 39.5, MODE_HEATING).valveMap.shadowSeconds(), 1e-9, "0.5 under");
            assertEquals(0.0, held(11, 40.51, MODE_HEATING).valveMap.shadowSeconds(), 0.0, "0.51 over");
            assertEquals(0.0, held(11, 39.49, MODE_HEATING).valveMap.shadowSeconds(), 0.0, "0.51 under");
        }

        @Test
        void outsideHeatingItIsNotScored() {
            HeatingController loop = held(11, 40.0, MODE_HOLD);
            assertTrue(loop.valveMap.settled());
            assertEquals(0.0, loop.valveMap.shadowSeconds(), 0.0);
        }

        @Test
        void withoutASupplyReadingItIsNotScored() {
            HeatingController loop = held(11, 40.0, MODE_HEATING);
            double before = loop.valveMap.shadowSeconds();
            shadow(loop, inputs(null, 30.0, 75.0, 30.0), MODE_HEATING, 40.0);
            assertEquals(before, loop.valveMap.shadowSeconds(), 0.0);
        }

        // --- TestItOnlyWatches --------------------------------------------------------------------

        /**
         * TestItOnlyWatches.test_the_valve_moves_exactly_as_it_would_without_it: with the
         * feedforward and the map's gain off, a full map and a boiler reading change nothing.
         */
        @Test
        void theValveMovesExactlyAsItWouldWithoutIt() {
            Tuning off = new Tuning();
            off.valveFeedforwardGain = 0.0;
            off.valveMapGain = false;
            Tuning alsoOff = new Tuning();
            alsoOff.valveFeedforwardGain = 0.0;
            alsoOff.valveMapGain = false;
            HeatingController plain = made(off, running(), null);
            HeatingController mapped = made(alsoOff, running(), Valves.linjar());
            for (int cycle = 0; cycle < 120; cycle++) {
                double flow = 40.0 + (cycle % 7) * 0.3;
                Turn a = heating(plain, inputs(flow, 33.0, null, 30.0), 41.0);
                Turn b = heating(mapped, inputs(flow, 33.0, 78.0, 30.0), 41.0);
                assertEquals(plain.state.position, mapped.state.position, "cycle " + cycle + ": position");
                assertEquals(a.command(), b.command(), "cycle " + cycle + ": command");
            }
        }
    }

    /** _inner_loop: the valve position for this cycle. */
    @Nested
    class TheInnerLoop {

        /** Regulating, with something to throw away. */
        HeatingController busy() {
            HeatingController loop = made(running(), null);
            loop.state.integral = 25.0;
            loop.state.lastFeedforward = 20.0;
            loop.state.lastFlow = 33.0;
            loop.state.position = 50.0;
            return loop;
        }

        /** TestStoppedIsOneIdea.test_every_stopped_mode_shuts_the_valve, and what it does to the state. */
        @Test
        void everyStoppedModeShutsTheValve() {
            assertEquals(List.of(MODE_OFF, MODE_SUMMER, MODE_WARM, MODE_COAST).size(), MODES_STOPPED.size());
            for (String mode : MODES_STOPPED) {
                for (Double flow : Arrays.asList(40.0, null)) {
                    HeatingController loop = busy();
                    String what = mode + ", flow " + flow;
                    assertEquals(new Inner(0.0, null, 0.0), inner(loop, inputs(flow, 30.0, null, 30.0), mode, 45.0),
                            what);
                    assertEquals(0.0, loop.state.integral, 0.0, what + ": integral");
                    assertNull(loop.state.lastFeedforward, what + ": last_feedforward");
                    assertTrue(loop.state.needsReseed, what + ": needs_reseed");
                    assertEquals(flow, loop.state.lastFlow, what + ": last_flow is the reading");
                    assertEquals(50.0, loop.state.position, what + ": position is the command's");
                }
            }
        }

        /** TestStoppedIsOneIdea.test_and_the_regulating_ones_do_not */
        @Test
        void andTheRegulatingOnesDoNot() {
            HeatingController loop = made(new LearnedState(), null);
            loop.state.position = 50.0;
            Inner got = inner(loop, inputs(40.0, 30.0, null, null), MODE_HEATING, 45.0);
            assertTrue(got.position() > 0.0, "opens");
            assertNotNull(got.error(), "an error");
        }

        @Test
        void theFailsafeIsItsPosition() {
            HeatingController loop = busy();
            loop.tuning.failsafePosition = 70.0;
            assertEquals(new Inner(70.0, null, 0.0), inner(loop, inputs(40.0, 30.0, null, 30.0), MODE_FAILSAFE, 45.0));
            assertEquals(0.0, loop.state.integral, 0.0, "integral");
            assertNull(loop.state.lastFeedforward, "last_feedforward");
            assertTrue(loop.state.needsReseed, "needs_reseed");
            assertNull(loop.state.lastFlow, "last_flow: none, whatever the reading");
        }

        /** A fixed valve: no loop to close, reseeded on the way back; the feedforward's memory is left. */
        @Test
        void emergencyIsTheFixedPosition() {
            HeatingController loop = busy();
            loop.tuning.emergencyPosition = 40.0;
            assertEquals(new Inner(40.0, null, 0.0),
                    inner(loop, inputs(42.0, 30.0, null, 30.0), MODE_EMERGENCY, 45.0));
            assertEquals(0.0, loop.state.integral, 0.0, "integral");
            assertTrue(loop.state.needsReseed, "needs_reseed");
            assertEquals(42.0, loop.state.lastFlow, "last_flow is the reading");
            assertEquals(20.0, loop.state.lastFeedforward, "last_feedforward left as it was");
        }

        @Test
        void emergencyIsKeptWithinTheTravel() {
            HeatingController loop = busy();
            loop.tuning.emergencyPosition = 130.0;
            assertEquals(100.0, inner(loop, inputs(42.0, 30.0, null, 30.0), MODE_EMERGENCY, 45.0).position(), 0.0);
            loop.tuning.emergencyPosition = -10.0;
            assertEquals(0.0, inner(loop, inputs(42.0, 30.0, null, 30.0), MODE_EMERGENCY, 45.0).position(), 0.0);
        }

        @Test
        void holdKeepsTheLastCommand() {
            HeatingController loop = busy();
            loop.state.position = 37.0;
            assertEquals(new Inner(37.0, null, 0.0), inner(loop, inputs(null, 30.0, null, 30.0), MODE_HOLD, 45.0));
            assertNull(loop.state.lastFlow, "the derivative starts again");
            assertEquals(25.0, loop.state.integral, 0.0, "integral kept");
            assertEquals(20.0, loop.state.lastFeedforward, "last_feedforward kept");
        }

        @Test
        void holdWithoutACommandIsTheFailsafePosition() {
            HeatingController loop = busy();
            loop.state.position = null;
            loop.tuning.failsafePosition = 70.0;
            assertEquals(new Inner(70.0, null, 0.0), inner(loop, inputs(null, 30.0, null, 30.0), MODE_HOLD, 45.0));
        }

        /** reseed_after_seconds is 300: a blink of the sensor has invalidated nothing (>=). */
        @Test
        void holdReseedsOnlyOnceTheSensorHasBeenGoneLongEnough() {
            HeatingController blink = busy();
            blink.state.secondsWithoutFlow = 299.0;
            inner(blink, inputs(null, 30.0, null, 30.0), MODE_HOLD, 45.0);
            assertFalse(blink.state.needsReseed, "299 s");

            HeatingController gone = busy();
            gone.state.secondsWithoutFlow = 300.0;
            inner(gone, inputs(null, 30.0, null, 30.0), MODE_HOLD, 45.0);
            assertTrue(gone.state.needsReseed, "300 s");
        }

        /** The loop saturates on the cap like on an end stop, integral and all. */
        @Test
        void theCapIsAnEndStop() {
            HeatingController loop = made(running(), null);
            loop.state.integral = 50.0;
            loop.state.lastFlow = 40.0;
            Inner capped = inner(loop, inputs(40.0, 30.0, null, 30.0), MODE_HEATING, 40.0, DT, 20.0);
            assertEquals(20.0, capped.position(), 1e-9, "position");
            assertEquals(20.0, loop.state.integral, 1e-9, "integral on the cap");

            Inner lifted = inner(loop, inputs(40.0, 30.0, null, 30.0), MODE_HEATING, 40.0, DT, null);
            assertEquals(20.0, lifted.position(), 1e-9, "off it from where it stood, not from 50");
        }

        @Test
        void aCapWellUnderWhatItWantsHoldsItThere() {
            HeatingController loop = made(running(), null);
            loop.state.integral = 50.0;
            loop.state.lastFlow = 30.0;
            Inner got = inner(loop, inputs(30.0, 30.0, null, 30.0), MODE_HEATING, 45.0, DT, 20.0);
            assertEquals(20.0, got.position(), 1e-9, "position");
            assertTrue(loop.state.integral >= 0.0 && loop.state.integral <= 20.0, "integral " + loop.state.integral);
        }

        @Test
        void aCapOutsideTheTravelIsTheTravel() {
            HeatingController under = made(running(), null);
            under.state.integral = 50.0;
            under.state.lastFlow = 40.0;
            assertEquals(0.0, inner(under, inputs(40.0, 30.0, null, 30.0), MODE_HEATING, 40.0, DT, -5.0).position(),
                    1e-9, "below nought");

            HeatingController over = made(running(), null);
            over.state.integral = 50.0;
            over.state.lastFlow = 40.0;
            assertEquals(50.0, inner(over, inputs(40.0, 30.0, null, 30.0), MODE_HEATING, 40.0, DT, 130.0).position(),
                    1e-9, "above a hundred");
        }

        @Test
        void theStartIsUnderTheCapToo() {
            HeatingController loop = made(gained(0.4), null);
            Inner got = inner(loop, inputs(25.0, 24.4, null, 0.0), MODE_HEATING, 30.8, DT, 10.0);
            assertEquals(10.0, loop.state.resumePosition, 1e-9, "resume_position");
            assertEquals(10.0, got.position(), 1e-9);
        }

        // --- the start after a stop, and the wait for the water -----------------------------------

        /** After a stop, nothing sent: (30.8 - 24.4) / 0.4 = 16 % from the gain, kp 3.5 at that gain. */
        HeatingController restarted(double holdSeconds) {
            HeatingController loop = made(gained(0.4), null);
            loop.tuning.resumeHoldSeconds = holdSeconds;
            return loop;
        }

        @Test
        void itStandsAtTheStartWhileTheWaterIsOnItsWay() {
            HeatingController loop = restarted(180.0);
            loop.state.lastFeedforward = 12.0;
            Inner got = inner(loop, inputs(25.0, 24.4, null, 0.0), MODE_HEATING, 30.8);
            assertEquals(16.0, got.position(), 1e-9, "position");
            assertEquals(30.8 - 25.0, got.error(), 1e-9, "error");
            assertEquals(3.5, got.kp(), 1e-9, "kp");
            assertFalse(loop.state.needsReseed, "needs_reseed");
            assertEquals(16.0, loop.state.resumePosition, 1e-9, "resume_position");
            assertEquals(150.0, loop.state.resumeHoldLeft, 1e-9, "resume_hold_left");
            assertEquals(16.0, loop.state.integral, 1e-9, "integral: bumpless at the start");
            assertEquals(25.0, loop.state.lastFlow, "last_flow");
            assertNull(loop.state.lastFeedforward, "last_feedforward");
        }

        /** The integral set so that the first output, proportional term and all, is the start. */
        @Test
        void onceTheSupplyIsThereItTakesOverWithoutAJump() {
            HeatingController loop = restarted(180.0);
            Inner got = inner(loop, inputs(30.8, 24.4, null, 0.0), MODE_HEATING, 30.8);
            assertEquals(16.0, got.position(), 1e-9, "position");
            assertEquals(0.0, got.error(), 1e-9, "error");
            assertEquals(0.0, loop.state.resumeHoldLeft, 0.0, "resume_hold_left");
            assertEquals(16.0, loop.state.integral, 1e-9, "integral");
        }

        /**
         * The wait over with the water still cold: 5.8 K under, 5.6 past the deadband. The
         * proportional term is folded into the integral, so the output is the start plus one
         * cycle of integral action, 3.5 / 150 * 5.6 * 30.
         */
        @Test
        void whenTheWaitIsOverItTakesOverWhereverTheWaterIs() {
            HeatingController loop = restarted(30.0);
            Inner got = inner(loop, inputs(25.0, 24.4, null, 0.0), MODE_HEATING, 30.8);
            assertEquals(16.0 + 3.5 / 150.0 * 5.6 * 30.0, got.position(), 1e-9, "position");
            assertEquals(30.8 - 25.0, got.error(), 1e-9, "error");
            assertEquals(0.0, loop.state.resumeHoldLeft, 0.0, "resume_hold_left");
            assertEquals(16.0 - 3.5 * 5.6 + 3.5 / 150.0 * 5.6 * 30.0, loop.state.integral, 1e-9, "integral");
        }

        /**
         * The handover integral is clamped to +-100 before the PID sees it. A start near the
         * top with the supply 10 K over the setpoint folds in a proportional term of
         * 3.5 * 9.8 = 34.3, so unclamped the integral would be 129.3 and the first output
         * 88.1 instead of 58.8: 100 + the integral action 3.5 / 150 * -9.8 * 30, minus 34.3.
         */
        @Test
        void theHandoverIntegralIsClampedToTheValve() {
            HeatingController loop = made(running(), null);
            loop.state.position = 95.0;
            loop.state.resumePosition = 95.0;
            loop.state.resumeHoldLeft = 120.0;
            Inner got = inner(loop, inputs(40.8, 24.4, null, 95.0), MODE_HEATING, 30.8);
            double working = -9.8;
            double action = 3.5 / 150.0 * working * 30.0;
            assertEquals(100.0 + action + 3.5 * working, got.position(), 1e-9, "position");
            assertEquals(0.0, loop.state.resumeHoldLeft, 0.0, "resume_hold_left");
        }

        @Test
        void aSupplyOverTheSetpointTakesOverAtOnce() {
            HeatingController loop = restarted(180.0);
            inner(loop, inputs(32.0, 24.4, null, 0.0), MODE_HEATING, 30.8);
            assertEquals(0.0, loop.state.resumeHoldLeft, 0.0);
        }

        /** No start position to stand at: the wait is not counted down. */
        @Test
        void withoutAStartThereIsNoWait() {
            HeatingController loop = made(running(), null);
            loop.state.resumeHoldLeft = 100.0;
            loop.state.resumePosition = null;
            inner(loop, inputs(25.0, 24.4, null, 30.0), MODE_HEATING, 30.8);
            assertEquals(100.0, loop.state.resumeHoldLeft, 0.0);
        }

        @Test
        void withoutACommandItIsARestart() {
            HeatingController loop = made(running(), null);
            loop.state.position = null;
            loop.state.integral = 42.0;
            inner(loop, inputs(25.0, 24.4, null, null), MODE_HEATING, 30.8);
            assertEquals(16.0, loop.state.resumePosition, 1e-9, "resume_position from the gain");
            assertEquals(150.0, loop.state.resumeHoldLeft, 1e-9);
        }

        // --- the gain --------------------------------------------------------------------------

        @Test
        void theGainIsGentlerAtOnce() {
            HeatingController loop = made(running(), null);
            loop.state.lastKp = 8.0;
            Inner got = inner(loop, inputs(40.0, 30.0, null, 30.0), MODE_HEATING, 40.0);
            assertEquals(3.5, got.kp(), 1e-12);
            assertEquals(3.5, loop.state.lastKp, 1e-12, "last_kp");
        }

        @Test
        void theGainRisesByTheTimeConstant() {
            HeatingController loop = made(running(), null);
            loop.state.lastKp = 2.0;
            Inner got = inner(loop, inputs(40.0, 30.0, null, 30.0), MODE_HEATING, 40.0);
            double expected = 2.0 + 1.5 * (1.0 - Math.exp(-30.0 / 900.0));
            assertEquals(expected, got.kp(), 1e-12);
            assertEquals(expected, loop.state.lastKp, 1e-12, "last_kp");
        }

        @Test
        void withoutATimeConstantTheGainAsItIs() {
            HeatingController loop = made(running(), null);
            loop.tuning.kpRiseSeconds = 0.0;
            loop.state.lastKp = 2.0;
            assertEquals(3.5, inner(loop, inputs(40.0, 30.0, null, 30.0), MODE_HEATING, 40.0).kp(), 1e-12);
        }

        /** TestTheGainRisesSlowly.test_after_a_stop_it_starts_from_the_map: 3.5 * 2.5 at 10 % of the 15th. */
        @Test
        void afterAStopItStartsFromTheMap() {
            LearnedState state = running();
            state.position = 10.0;
            state.lastKp = 1.0;
            state.needsReseed = true;
            HeatingController loop = made(state, Valves.femtonde());
            assertEquals(3.5 * 2.5, inner(loop, inputs(34.0, 30.5, 83.8, 10.0), MODE_HEATING, 34.0).kp(), 1e-6);
        }

        @Test
        void withoutACommandTheGainStartsAfreshToo() {
            HeatingController loop = made(running(), null);
            loop.state.position = null;
            loop.state.lastKp = 1.0;
            assertEquals(3.5, inner(loop, inputs(40.0, 30.0, null, 30.0), MODE_HEATING, 40.0).kp(), 1e-12);
        }

        /** The gain scale is held within gain_scale_min and gain_scale_max. */
        @Test
        void theScaleIsBounded() {
            HeatingController strong = made(gained(5.0), null);
            strong.state.needsReseed = false;
            strong.state.position = 30.0;
            assertEquals(3.5 * 0.4, inner(strong, inputs(40.0, 30.0, null, 30.0), MODE_HEATING, 40.0).kp(), 1e-12,
                    "a strong valve");
            HeatingController none = made(gained(0.0), null);
            none.state.needsReseed = false;
            none.state.position = 30.0;
            assertEquals(3.5 * 2.5, inner(none, inputs(40.0, 30.0, null, 30.0), MODE_HEATING, 40.0).kp(), 1e-12,
                    "no gain is 0.05");
        }


        // --- TestTheLoopsGainFromTheMap: Kp rescaled by the valve's gain where it stands -----------

        double kp(double position, Double boiler, ValveMap valve, boolean mapGain) {
            LearnedState state = running();
            state.processGain = 0.05;
            state.position = position;
            HeatingController loop = made(state, valve);
            loop.tuning.valveMapGain = mapGain;
            return inner(loop, inputs(40.0, 30.0, boiler, position), MODE_HEATING, 40.0).kp();
        }

        double kp(double position) {
            return kp(position, 80.0, Valves.dagens(), true);
        }

        /** test_an_open_valve_gets_a_gentler_gain_than_a_nearly_shut_one */
        @Test
        void anOpenValveGetsAGentlerGainThanANearlyShutOne() {
            assertTrue(kp(35.0) < 0.5 * kp(12.0));
        }

        /** test_by_what_the_map_says */
        @Test
        void theGainByWhatTheMapSays() {
            Double gain = Valves.dagens().gainAt(35.0, 50.0);
            assertNotNull(gain);
            assertEquals(3.5 * 0.4 / gain, kp(35.0), 1e-6);
        }

        /** test_within_the_same_bounds */
        @Test
        void withinTheSameBounds() {
            assertEquals(3.5 * 2.5, kp(2.0, 80.0, Valves.brant(), true), 1e-6);
        }

        /** test_without_a_boiler_reading_the_learned_gain */
        @Test
        void withoutABoilerReadingTheLearnedGain() {
            assertEquals(3.5 * 2.5, kp(35.0, null, Valves.dagens(), true), 1e-6);
        }

        /** test_where_the_map_has_not_been_the_learned_gain */
        @Test
        void whereTheMapHasNotBeenTheLearnedGain() {
            assertEquals(3.5 * 2.5, kp(35.0, 80.0, Valves.hog(), true), 1e-6);
        }

        /** test_switched_off_the_learned_gain */
        @Test
        void switchedOffTheLearnedGain() {
            assertEquals(3.5 * 2.5, kp(35.0, 80.0, Valves.dagens(), false), 1e-6);
        }

        /** test_on_by_default (and TestTheGainRisesSlowly.test_on_by_default) */
        @Test
        void theGainFromTheMapIsOnByDefault() {
            assertTrue(new Tuning().valveMapGain);
            assertEquals(900.0, new Tuning().kpRiseSeconds, 0.0);
        }

        // --- TestWaitingForTheWater -------------------------------------------------------------

        HeatingController waiting(double holdSeconds) {
            HeatingController loop = made(gained(0.46), Valves.mattprior());
            loop.tuning.resumeHoldSeconds = holdSeconds;
            return loop;
        }

        Turn water(HeatingController loop, double flow) {
            return heating(loop, inputs(flow, 24.4, 76.4, 0.0), 30.8);
        }

        /** TestWaitingForTheWater.test_the_first_command_is_the_start_position */
        @Test
        void theFirstCommandIsTheStartPosition() {
            Double start = Valves.mattprior().positionFor(30.8, 24.4, 76.4);
            assertNotNull(start);
            assertEquals(Math.rint(start), water(waiting(180.0), 24.6).command());
        }

        /** TestWaitingForTheWater.test_it_stands_there_while_the_water_is_on_its_way */
        @Test
        void itStandsThereWhileTheWaterIsOnItsWay() {
            HeatingController loop = waiting(180.0);
            water(loop, 24.6);
            Double first = loop.state.position;
            for (int i = 0; i < 4; i++) {
                water(loop, 24.8);
            }
            assertNotNull(first);
            assertEquals(first, loop.state.position);
        }

        /** TestWaitingForTheWater.test_once_the_supply_is_there_the_loop_takes_over_without_a_jump */
        @Test
        void onceTheSupplyIsThereTheLoopTakesOverWithoutAJump() {
            HeatingController loop = waiting(180.0);
            water(loop, 24.6);
            double first = loop.state.position;
            water(loop, 26.0);
            water(loop, 30.8);
            assertTrue(Math.abs(loop.state.position - first) <= 1.0, "no jump: " + first + " to " + loop.state.position);
            water(loop, 33.0);
            assertTrue(loop.state.position < first, "and then it regulates");
        }

        /** TestWaitingForTheWater.test_after_the_wait_it_regulates_even_if_the_water_never_came */
        @Test
        void afterTheWaitItRegulatesEvenIfTheWaterNeverCame() {
            HeatingController loop = waiting(90.0);
            water(loop, 24.6);
            double first = loop.state.position;
            for (int i = 0; i < 5; i++) {
                water(loop, 24.6);
            }
            assertTrue(loop.state.position > first);
        }

        /** TestWaitingForTheWater.test_taking_over_from_a_cold_supply_is_no_jump_either */
        @Test
        void takingOverFromAColdSupplyIsNoJumpEither() {
            HeatingController loop = waiting(90.0);
            water(loop, 24.6);
            double first = loop.state.position;
            water(loop, 24.6);
            water(loop, 24.6);
            assertTrue(Math.abs(loop.state.position - first) <= 5.0, first + " to " + loop.state.position);
        }

        /** TestWaitingForTheWater.test_three_minutes_by_default */
        @Test
        void theWaitIsThreeMinutesByDefault() {
            assertEquals(180.0, new Tuning().resumeHoldSeconds, 0.0);
        }

        /** TestWaitingForTheWater.test_a_running_loop_never_waits */
        @Test
        void aRunningLoopNeverWaits() {
            HeatingController loop = made(running(), Valves.matt());
            loop.state.lastFlow = 40.0;
            heating(loop, inputs(38.0, 33.0, 78.0, 30.0), 45.0);
            assertNotEquals(30.0, loop.state.position);
            assertEquals(0.0, loop.state.resumeHoldLeft, 0.0);
        }

        // --- TestTheGainRisesSlowly.under ---------------------------------------------------------

        /**
         * A loop on its setpoint of 34 at 10 % on the map of the 15th, then the supply 2.2 K
         * under it: the valve's positions, cycle by cycle, as the boiler holds and the supply
         * waits for the water.
         */
        List<Double> under(double rise, int cycles) {
            LearnedState state = running();
            Tuning tuning = new Tuning();
            tuning.kpRiseSeconds = rise;
            HeatingController loop = made(tuning, state, Valves.femtonde());
            for (int i = 0; i < 3; i++) {
                heating(loop, inputs(34.0, 30.5, 83.8, 10.0), 34.0);
                state.position = 10.0;
                state.integral = 10.0;
            }
            double position = 10.0;
            List<Double> positions = new ArrayList<>();
            for (int i = 0; i < cycles; i++) {
                Turn turn = heating(loop, inputs(34.0 - 2.2, 30.5, 83.8, position), 34.0);
                if (turn.command() != null) {
                    position = turn.command();
                }
                positions.add(position);
            }
            return positions;
        }

        /** TestTheGainRisesSlowly.test_a_valve_where_the_map_bends_is_not_thrown_back_and_forth */
        @Test
        void aValveWhereTheMapBendsIsNotThrownBackAndForth() {
            List<Double> after = under(900.0, 8).subList(1, 8);
            List<Double> sorted = new ArrayList<>(after);
            sorted.sort(null);
            assertEquals(sorted, after, "opens, and does not close again");
        }

        /** TestTheGainRisesSlowly.test_as_it_was_before: the gain from the map cycle by cycle throws it. */
        @Test
        void asItWasBefore() {
            List<Double> after = under(0.0, 8).subList(1, 8);
            double most = Double.NEGATIVE_INFINITY;
            double least = Double.POSITIVE_INFINITY;
            for (int i = 1; i < after.size(); i++) {
                double step = after.get(i) - after.get(i - 1);
                most = Math.max(most, step);
                least = Math.min(least, step);
            }
            assertTrue(most > 5.0, "thrown open: " + after);
            assertTrue(least < -3.0, "and back: " + after);
        }

        // --- TestFixedSupply and TestFixedValve (test_emergency.py) -----------------------------

        /** test_emergency.py's loop(): the fixed valve at 40, the fixed supply at 35. */
        HeatingController emergency() {
            Tuning tuning = new Tuning();
            tuning.emergencyPosition = 40.0;
            tuning.emergencyFlow = 35.0;
            return made(tuning, null, null);
        }

        /** test_emergency.py's inputs(): flow 45, return 38, the valve at 30. */
        ControlInputs urgent(String emergency, Double flow) {
            ControlInputs inputs = inputs(flow, 38.0, null, 30.0);
            inputs.emergency = emergency;
            return inputs;
        }

        Turn fixed(HeatingController loop, String emergency, Double flow) {
            return cycle(loop, urgent(emergency, flow), MODE_EMERGENCY, 35.0);
        }

        /** TestFixedSupply.test_the_inner_loop_steers_to_it: past the start's wait for the water. */
        @Test
        void aFixedSupplyIsSteeredTo() {
            HeatingController cold = emergency();
            HeatingController hot = emergency();
            Turn coldTurn = null;
            for (int i = 0; i < 8; i++) {
                coldTurn = fixed(cold, EMERGENCY_FLOW, 30.0);
                fixed(hot, EMERGENCY_FLOW, 40.0);
            }
            assertEquals(5.0, coldTurn.inner().error(), 1e-9, "flow_error");
            assertTrue(cold.state.position > hot.state.position, cold.state.position + " over " + hot.state.position);
        }

        /** TestFixedSupply.test_without_a_supply_reading_the_valve_holds */
        @Test
        void aFixedSupplyWithoutAReadingHolds() {
            HeatingController loop = emergency();
            fixed(loop, EMERGENCY_FLOW, 30.0);
            Double first = loop.state.position;
            Turn turn = fixed(loop, EMERGENCY_FLOW, null);
            assertNotNull(first);
            assertEquals(first, loop.state.position);
            assertNull(turn.command());
        }

        /** TestFixedSupply.test_and_after_long_enough_goes_to_the_failsafe_position: 630 s. */
        @Test
        void aFixedSupplyLongWithoutAReadingGoesToTheFailsafe() {
            HeatingController loop = emergency();
            loop.tuning.failsafePosition = 100.0;
            fixed(loop, EMERGENCY_FLOW, 30.0);
            for (int i = 0; i < 21; i++) {
                fixed(loop, EMERGENCY_FLOW, null);
            }
            assertEquals(100.0, loop.state.position);
        }

        /** TestFixedValve.test_the_valve_goes_where_it_was_told */
        @Test
        void aFixedValveGoesWhereItWasTold() {
            assertEquals(40.0, fixed(emergency(), EMERGENCY_VALVE, 45.0).command());
        }

        /** TestFixedValve.test_and_stays_there_whatever_the_supply_does */
        @Test
        void andStaysThereWhateverTheSupplyDoes() {
            HeatingController loop = emergency();
            fixed(loop, EMERGENCY_VALVE, 45.0);
            for (double flow : new double[] {20.0, 70.0}) {
                fixed(loop, EMERGENCY_VALVE, flow);
                assertEquals(40.0, loop.state.position, "flow " + flow);
            }
        }

        /** TestFixedValve.test_it_needs_no_sensor_at_all: past failsafe_after_seconds. */
        @Test
        void aFixedValveNeedsNoSensorAtAll() {
            HeatingController loop = emergency();
            for (int i = 0; i < 40; i++) {
                ControlInputs nothing = inputs(null, null, null, 30.0);
                nothing.emergency = EMERGENCY_VALVE;
                cycle(loop, nothing, MODE_EMERGENCY, 35.0);
            }
            assertEquals(40.0, loop.state.position);
        }
    }

    /** _command: the position to send, or nothing. */
    @Nested
    class TheCommand {

        HeatingController sent(Double position) {
            HeatingController loop = made();
            loop.state.position = position;
            return loop;
        }

        Double command(HeatingController loop, double target, Double reported) {
            return loop.command(target, reported, DT, loop.out);
        }

        @Test
        void theFirstIsAlwaysSent() {
            HeatingController loop = sent(null);
            loop.state.secondsAdrift = 100.0;
            assertEquals(37.0, command(loop, 37.4, null));
            assertEquals(37.0, loop.state.position, "position");
            assertEquals(0.0, loop.state.secondsAdrift, 0.0, "seconds_adrift");
        }

        /** Python's round takes a half to the even neighbour; Math.round would say 23, 24 and 1. */
        @Test
        void halfwayGoesToTheEvenPercent() {
            assertEquals(22.0, command(sent(null), 22.5, null), "22.5");
            assertEquals(24.0, command(sent(null), 23.5, null), "23.5");
            assertEquals(0.0, command(sent(null), 0.5, null), "0.5");
            assertEquals(2.0, command(sent(null), 1.5, null), "1.5");
            assertEquals(100.0, command(sent(null), 99.5, null), "99.5");
        }

        @Test
        void withinTheTravel() {
            assertEquals(100.0, command(sent(null), 130.0, null));
            assertEquals(0.0, command(sent(null), -20.0, null));
            assertEquals(100.0, command(sent(null), 100.5, null), "100.5 is held at 100 before it is rounded");
        }

        /** min_position_step is 1.5: the steps are whole percent, so 1 is too little and 2 enough. */
        @Test
        void aStepUnderTheMinimumIsNotSent() {
            HeatingController loop = sent(30.0);
            assertNull(command(loop, 31.0, 30.0), "1 %");
            assertEquals(30.0, loop.state.position, "position");
            assertEquals(32.0, command(loop, 32.0, 30.0), "2 %");
            assertEquals(32.0, loop.state.position, "position");
        }

        /** A step of exactly min_position_step moves (>=). */
        @Test
        void aStepOfExactlyTheMinimumIsSent() {
            HeatingController loop = sent(30.0);
            loop.tuning.minPositionStep = 2.0;
            assertNull(command(loop, 31.0, 30.0), "1 %");
            assertEquals(28.0, command(loop, 28.0, 30.0), "2 % down");
        }

        /** The end stops are worth reaching exactly, however small the step. */
        @Test
        void theEndStopsAreSentExactly() {
            assertEquals(100.0, command(sent(99.2), 100.0, 99.2), "wide open");
            assertEquals(0.0, command(sent(0.6), 0.3, 0.6), "shut");
            assertNull(command(sent(100.0), 99.7, 100.0), "already there");
            assertNull(command(sent(0.0), 0.0, 0.0), "already shut");
        }

        /** position_drift_limit is 5: a valve 5 off counts as adrift (<), 4.9 off does not. */
        @Test
        void aValveAtTheDriftLimitIsAdrift() {
            HeatingController off = sent(30.0);
            command(off, 30.0, 35.0);
            assertEquals(DT, off.state.secondsAdrift, 0.0, "5 off");

            HeatingController near = sent(30.0);
            near.state.secondsAdrift = 120.0;
            command(near, 30.0, 34.9);
            assertEquals(0.0, near.state.secondsAdrift, 0.0, "4.9 off");
        }

        @Test
        void withoutAReportNothingIsAdrift() {
            HeatingController loop = sent(30.0);
            loop.state.secondsAdrift = 120.0;
            command(loop, 30.0, null);
            assertEquals(0.0, loop.state.secondsAdrift, 0.0);
        }

        /** position_drift_seconds is 300: at 300 s it is sent again and flagged (>=), at 299 not yet. */
        @Test
        void aValveAdriftLongEnoughIsSentAgain() {
            HeatingController loop = sent(30.0);
            loop.state.secondsAdrift = 270.0;
            ControlOutput out = new ControlOutput();
            loop.out = out;
            assertEquals(30.0, loop.command(30.0, 10.0, DT, out));
            assertEquals(List.of("valve_adrift"), out.flags, "flags");
            assertEquals(0.0, loop.state.secondsAdrift, 0.0, "the clock starts again");

            HeatingController early = sent(30.0);
            early.state.secondsAdrift = 269.0;
            ControlOutput quiet = new ControlOutput();
            early.out = quiet;
            assertNull(early.command(30.0, 10.0, DT, quiet));
            assertEquals(List.of(), quiet.flags, "flags");
            assertEquals(299.0, early.state.secondsAdrift, 0.0, "seconds_adrift");
        }

        @Test
        void aMoveStartsTheDriftClockAgain() {
            HeatingController loop = sent(30.0);
            loop.state.secondsAdrift = 120.0;
            assertEquals(40.0, command(loop, 40.0, 10.0));
            assertEquals(0.0, loop.state.secondsAdrift, 0.0);
        }

        @Test
        void theDriftClockRunsOnTheCyclesTime() {
            HeatingController loop = sent(30.0);
            loop.state.secondsAdrift = 100.0;
            loop.command(30.0, 10.0, 45.0, loop.out);
            assertEquals(145.0, loop.state.secondsAdrift, 0.0);
        }
    }

    /** Cases worked out by the Python version (verktyg/facit.py). */
    @Nested
    @Tag("python")
    class SameAsPython {
        static final double PID = 1e-6;
        static final double MAP = 1e-6;

        static String text(String cell) {
            return cell == null ? "" : cell;
        }

        static List<String> words(String cell) {
            return cell == null || cell.isEmpty() ? List.of() : Arrays.asList(cell.split("\\|", -1));
        }

        static void assertNumbers(List<Double> expected, List<Double> actual, double close, String what) {
            assertEquals(expected.size(), actual.size(), what + ": how many");
            for (int i = 0; i < expected.size(); i++) {
                assertClose(expected.get(i), actual.get(i), close, what + "[" + i + "]");
            }
        }

        static void assertTable(String share, String weight, ValveMap valve, double close) {
            List<Double> shares = new ArrayList<>();
            List<Double> weights = new ArrayList<>();
            for (int band = 0; band < ValveMap.BANDS; band++) {
                shares.add(valve.share(band));
                weights.add(valve.weight(band));
            }
            assertNumbers(numbers(share), shares, close, "share");
            assertNumbers(numbers(weight), weights, close, "weight");
        }

        static HeatingController made(Tuning tuning, String valve, String processGain) {
            HeatingController loop = new HeatingController(tuning, new LearnedState(), null, null,
                    Valves.copy(valve), null);
            if (processGain != null) {
                loop.state.processGain = required(processGain);
            }
            loop.out = new ControlOutput();
            return loop;
        }

        static ControlInputs inputs(double dt, String flow, String ret, String boiler, String position) {
            ControlInputs inputs = new ControlInputs(dt);
            inputs.flow = number(flow);
            inputs.ret = number(ret);
            inputs.boiler = number(boiler);
            inputs.position = number(position);
            return inputs;
        }

        /** The recipes played from the file are the maps the Java recipes make. */
        @ParameterizedTest
        @CsvFileSource(resources = "/valve_maps.csv", delimiter = ';', numLinesToSkip = 1, nullValues = "",
                ignoreLeadingAndTrailingWhitespace = false, maxCharsPerColumn = 65536)
        void sameValveMaps(String name, String horizonSeconds, String settleSeconds, String minLift,
                           String minBandSeconds, String segments, String filled) {
            ValveMap played = new ValveMap(required(horizonSeconds), required(settleSeconds), required(minLift),
                    required(minBandSeconds));
            Valves.replay(played, segments);
            if (bool(filled)) {
                played.fillPrior();
            }
            ValveMap java = Valves.recipe(name);
            for (int band = 0; band < ValveMap.BANDS; band++) {
                assertClose(played.share(band), java.share(band), "share " + band);
                assertClose(played.weight(band), java.weight(band), "weight " + band);
            }
            assertEquals(played.settled(), java.settled(), "settled");
            ValveMap copied = Valves.copy(name);
            for (int band = 0; band < ValveMap.BANDS; band++) {
                assertClose(played.share(band), copied.share(band), "copy: share " + band);
            }
        }

        @ParameterizedTest
        @CsvFileSource(resources = "/shadow_valve_map.csv", delimiter = ';', numLinesToSkip = 1, nullValues = "",
                ignoreLeadingAndTrailingWhitespace = false, maxCharsPerColumn = 65536)
        void sameShadowValveMap(String valve, String mode, String flowSetpoint, String position, String flow,
                                String ret, String boiler, String dt, String cycles, String learning, String why,
                                String valveMapPosition, String settled, String shadowError, String shadowSeconds,
                                String share, String weight) {
            HeatingController loop = made(new Tuning(), valve, null);
            ControlInputs in = inputs(required(dt), flow, ret, boiler, position);
            ControlOutput out = null;
            int times = Integer.parseInt(cycles);
            for (int i = 0; i < times; i++) {
                out = new ControlOutput();
                loop.out = out;
                loop.shadowValveMap(in, mode, required(flowSetpoint), required(dt), out);
            }
            assertNotNull(out, "at least one cycle");
            LearnerStatus said = out.learning.get(LEARN_VALVE_MAP);
            assertNotNull(said, "said");
            assertEquals(bool(learning), said.learning(), "learning");
            assertEquals(text(why), said.why(), "why");
            assertNull(said.number(), "value");
            assertClose(number(valveMapPosition), out.valveMapPosition, MAP, "valve_map_position");
            assertEquals(bool(settled), loop.valveMap.settled(), "settled");
            assertClose(number(shadowError), loop.valveMap.shadowError(), MAP, "shadow_error");
            assertClose(required(shadowSeconds), loop.valveMap.shadowSeconds(), MAP, "shadow_seconds");
            assertTable(share, weight, loop.valveMap, MAP);
        }

        @ParameterizedTest
        @CsvFileSource(resources = "/feed_forward.csv", delimiter = ';', numLinesToSkip = 1, nullValues = "",
                ignoreLeadingAndTrailingWhitespace = false, maxCharsPerColumn = 65536)
        void sameFeedForward(String valve, String gain, String step, String integralBefore,
                             String lastFeedforwardBefore, String flowSetpoint, String ret, String boiler,
                             String integralAfter, String lastFeedforwardAfter) {
            Tuning tuning = new Tuning();
            tuning.valveFeedforwardGain = required(gain);
            tuning.valveFeedforwardStep = required(step);
            HeatingController loop = made(tuning, valve, null);
            loop.state.integral = required(integralBefore);
            loop.state.lastFeedforward = number(lastFeedforwardBefore);

            loop.feedForward(inputs(30.0, null, ret, boiler, null), required(flowSetpoint));

            assertClose(required(integralAfter), loop.state.integral, "integral after");
            assertClose(number(lastFeedforwardAfter), loop.state.lastFeedforward, "last_feedforward after");
        }

        @ParameterizedTest
        @CsvFileSource(resources = "/inner_mode.csv", delimiter = ';', numLinesToSkip = 1, nullValues = "",
                ignoreLeadingAndTrailingWhitespace = false, maxCharsPerColumn = 65536)
        void sameInnerMode(String mode, String emergency, String flow, String secondsWithoutFlow,
                           String failsafeAfterSeconds, String result) {
            Tuning tuning = new Tuning();
            tuning.failsafeAfterSeconds = required(failsafeAfterSeconds);
            HeatingController loop = new HeatingController(tuning, new LearnedState(), null, null, null, null);
            loop.state.secondsWithoutFlow = required(secondsWithoutFlow);
            ControlInputs in = new ControlInputs(30.0);
            in.flow = number(flow);
            assertEquals(result, loop.innerMode(in, mode, text(emergency)), "result");
        }

        @ParameterizedTest
        @CsvFileSource(resources = "/valve_gain.csv", delimiter = ';', numLinesToSkip = 1, nullValues = "",
                ignoreLeadingAndTrailingWhitespace = false, maxCharsPerColumn = 65536)
        void sameValveGain(String valve, String valveMapGain, String processGain, String statePosition,
                           String position, String boiler, String ret, String result) {
            Tuning tuning = new Tuning();
            tuning.valveMapGain = bool(valveMapGain);
            HeatingController loop = made(tuning, valve, processGain);
            loop.state.position = number(statePosition);
            assertClose(required(result), loop.valveGain(inputs(30.0, null, ret, boiler, position)), "result");
        }

        @ParameterizedTest
        @CsvFileSource(resources = "/resume_position.csv", delimiter = ';', numLinesToSkip = 1, nullValues = "",
                ignoreLeadingAndTrailingWhitespace = false, maxCharsPerColumn = 65536)
        void sameResumePosition(String valve, String needsReseed, String processGain, String resumePositionMax,
                                String position, String flowSetpoint, String ret, String boiler, String result) {
            Tuning tuning = new Tuning();
            tuning.resumePositionMax = required(resumePositionMax);
            HeatingController loop = made(tuning, valve, processGain);
            loop.state.needsReseed = bool(needsReseed);
            assertClose(required(result),
                    loop.resumePosition(inputs(30.0, null, ret, boiler, position), required(flowSetpoint)), "result");
        }

        @ParameterizedTest
        @CsvFileSource(resources = "/command.csv", delimiter = ';', numLinesToSkip = 1, nullValues = "",
                ignoreLeadingAndTrailingWhitespace = false, maxCharsPerColumn = 65536)
        void sameCommand(String minPositionStep, String positionDriftLimit, String positionDriftSeconds,
                         String positionBefore, String adriftBefore, String target, String reported, String dt,
                         String result, String positionAfter, String adriftAfter, String flags) {
            Tuning tuning = new Tuning();
            tuning.minPositionStep = required(minPositionStep);
            tuning.positionDriftLimit = required(positionDriftLimit);
            tuning.positionDriftSeconds = required(positionDriftSeconds);
            HeatingController loop = new HeatingController(tuning, new LearnedState(), null, null, null, null);
            loop.state.position = number(positionBefore);
            loop.state.secondsAdrift = required(adriftBefore);
            ControlOutput out = new ControlOutput();
            loop.out = out;

            Double got = loop.command(required(target), number(reported), required(dt), out);

            assertClose(number(result), got, "result");
            assertClose(number(positionAfter), loop.state.position, "position after");
            assertClose(required(adriftAfter), loop.state.secondsAdrift, "seconds_adrift after");
            assertEquals(words(flags), out.flags, "flags");
        }

        @ParameterizedTest
        @CsvFileSource(resources = "/inner_loop.csv", delimiter = ';', numLinesToSkip = 1, nullValues = "",
                ignoreLeadingAndTrailingWhitespace = false, maxCharsPerColumn = 65536)
        void sameInnerLoop(String valve, String tuningCell, String integralBefore, String lastFlowBefore,
                           String positionBefore, String needsReseedBefore, String resumePositionBefore,
                           String resumeHoldLeftBefore, String lastFeedforwardBefore, String lastKpBefore,
                           String processGain, String secondsWithoutFlow, String mode, String flow, String ret,
                           String boiler, String position, String flowSetpoint, String controlDt, String cap,
                           String resultPosition, String resultError, String resultKp, String integralAfter,
                           String lastFlowAfter, String positionAfter, String needsReseedAfter,
                           String resumePositionAfter, String resumeHoldLeftAfter, String lastFeedforwardAfter,
                           String lastKpAfter) {
            HeatingController loop = made(Model.tuningFromDict(dict(tuningCell)), valve, processGain);
            LearnedState state = loop.state;
            state.integral = required(integralBefore);
            state.lastFlow = number(lastFlowBefore);
            state.position = number(positionBefore);
            state.needsReseed = bool(needsReseedBefore);
            state.resumePosition = number(resumePositionBefore);
            state.resumeHoldLeft = required(resumeHoldLeftBefore);
            state.lastFeedforward = number(lastFeedforwardBefore);
            state.lastKp = number(lastKpBefore);
            state.secondsWithoutFlow = required(secondsWithoutFlow);
            double dt = required(controlDt);

            Inner got = loop.innerLoop(inputs(dt, flow, ret, boiler, position), mode, required(flowSetpoint), dt,
                    number(cap));

            assertNotNull(got, "innerLoop gave no answer");
            assertClose(required(resultPosition), got.position(), PID, "result position");
            assertClose(number(resultError), got.error(), "result error");
            assertClose(required(resultKp), got.kp(), PID, "result kp");
            assertClose(required(integralAfter), state.integral, PID, "integral after");
            assertClose(number(lastFlowAfter), state.lastFlow, "last_flow after");
            assertClose(number(positionAfter), state.position, "position after");
            assertEquals(bool(needsReseedAfter), state.needsReseed, "needs_reseed after");
            assertClose(number(resumePositionAfter), state.resumePosition, PID, "resume_position after");
            assertClose(required(resumeHoldLeftAfter), state.resumeHoldLeft, "resume_hold_left after");
            assertClose(number(lastFeedforwardAfter), state.lastFeedforward, PID, "last_feedforward after");
            assertClose(number(lastKpAfter), state.lastKp, PID, "last_kp after");
        }

        /** cycles: mode:flow:ret:boiler:position:control_dt:cap/..., innerLoop then command each cycle. */
        @ParameterizedTest
        @CsvFileSource(resources = "/inner_loop_runs.csv", delimiter = ';', numLinesToSkip = 1, nullValues = "",
                ignoreLeadingAndTrailingWhitespace = false, maxCharsPerColumn = 65536)
        void sameInnerLoopRuns(String valve, String tuningCell, String processGain, String flowSetpoint,
                               String cycles, String positions, String errors, String kps, String commands,
                               String integralAfter, String needsReseedAfter, String resumeHoldLeftAfter,
                               String lastKpAfter, String lastFeedforwardAfter) {
            HeatingController loop = made(Model.tuningFromDict(dict(tuningCell)), valve, processGain);
            ControlOutput out = new ControlOutput();
            loop.out = out;
            List<Double> gotPositions = new ArrayList<>();
            List<Double> gotErrors = new ArrayList<>();
            List<Double> gotKps = new ArrayList<>();
            List<Double> gotCommands = new ArrayList<>();
            String[] steps = cycles.split("/", -1);
            for (int i = 0; i < steps.length; i++) {
                String[] c = steps[i].split(":", -1);
                assertEquals(7, c.length, "cycle " + i + ": mode:flow:ret:boiler:position:control_dt:cap");
                double dt = required(c[5]);
                ControlInputs in = inputs(dt, c[1], c[2], c[3], c[4]);
                Inner got = loop.innerLoop(in, c[0], required(flowSetpoint), dt, number(c[6]));
                assertNotNull(got, "cycle " + i + ": innerLoop gave no answer");
                gotPositions.add(got.position());
                gotErrors.add(got.error());
                gotKps.add(got.kp());
                gotCommands.add(loop.command(got.position(), in.position, dt, out));
            }
            assertNumbers(numbers(positions), gotPositions, PID, "positions");
            assertNumbers(numbers(errors), gotErrors, PID, "errors");
            assertNumbers(numbers(kps), gotKps, PID, "kps");
            assertNumbers(numbers(commands), gotCommands, PID, "commands");
            assertClose(required(integralAfter), loop.state.integral, PID, "integral after");
            assertEquals(bool(needsReseedAfter), loop.state.needsReseed, "needs_reseed after");
            assertClose(required(resumeHoldLeftAfter), loop.state.resumeHoldLeft, "resume_hold_left after");
            assertClose(number(lastKpAfter), loop.state.lastKp, PID, "last_kp after");
            assertClose(number(lastFeedforwardAfter), loop.state.lastFeedforward, PID, "last_feedforward after");
        }
    }
}
