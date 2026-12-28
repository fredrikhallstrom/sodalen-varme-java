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
import static se.sodalen.heating.house.Stored.number;
import static se.sodalen.heating.house.Stored.required;

import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvFileSource;
import se.sodalen.heating.curve.Bin;
import se.sodalen.heating.curve.Curve;
import se.sodalen.heating.curve.CurveFit;
import se.sodalen.heating.curve.PointTable;
import se.sodalen.heating.curve.Rules;
import se.sodalen.heating.estimate.Ewma;
import se.sodalen.heating.valve.ValveMap;

@DisplayName("Regulatorns tabell och förstärkning")
class TableAndGainTest {

    static HeatingController made(Tuning tuning, LearnedState state) {
        HeatingController loop = new HeatingController(tuning, state, null, null, null, null);
        loop.out = new ControlOutput();
        return loop;
    }

    static Tuning tuning(String cell) {
        return Model.tuningFromDict(dict(cell));
    }

    static ControlInputs inputs(double dt, Double flow, Double outdoor, Double position) {
        ControlInputs inputs = new ControlInputs(dt);
        inputs.flow = flow;
        inputs.outdoor = outdoor;
        inputs.position = position;
        return inputs;
    }

    static CurveFit table(boolean steerable, double slope) {
        List<Double> chain = steerable ? List.of(-17.0, -13.0, -9.0) : List.of();
        return new CurveFit(slope, 21.0, 0.8, -17.0, chain.size(), List.of(), chain);
    }

    @Nested
    class TheDeltaCalibration {

        @Test
        @DisplayName("Lär deltats skala från ett stabilt och läsbart prov")
        void learnsExpectedDeltaScale() {
            Tuning tuning = new Tuning();
            tuning.deltaSettleSeconds = 0.0;
            tuning.deltaFade = 0.0;
            tuning.deltaMinOvertemp = 10.0;
            tuning.deltaDesign = 10.0;
            LearnedState state = new LearnedState();
            state.deltaFilter = new Ewma(tuning.deltaFilterSeconds, 6.0);
            state.secondsSettled = tuning.deltaSettleSeconds;
            HeatingController loop = made(tuning, state);
            ControlInputs inputs = inputs(3600.0, 45.0, -5.0, 50.0);
            inputs.ret = 39.0;

            loop.calibrateExpectedDelta(inputs, 0.5, tuning.roomTarget, 3600.0);

            assertEquals(1.2, state.deltaScale.value(), 1e-12);
            LearnerStatus status = loop.out.learning.get(Model.LEARN_DELTA);
            assertNotNull(status);
            assertTrue(status.learning());
            assertEquals("", status.why());
        }

        @Test
        @DisplayName("Säger varför deltats skala inte kan läras utan retur")
        void reportsMissingReturn() {
            HeatingController loop = made(new Tuning(), new LearnedState());

            loop.calibrateExpectedDelta(inputs(30.0, 45.0, -5.0, 50.0),
                    0.5, 21.0, 30.0);

            LearnerStatus status = loop.out.learning.get(Model.LEARN_DELTA);
            assertNotNull(status);
            assertFalse(status.learning());
            assertEquals("no_return", status.why());
            assertNull(status.number());
        }
    }

    @Nested
    class TheTablePoints {

        @Test
        @DisplayName("Samlar en punkt när stabilitetsklockan når gränsen")
        void collectsPointAtSteadyThreshold() {
            Tuning tuning = new Tuning();
            tuning.tableSteadySeconds = 60.0;
            LearnedState state = new LearnedState();
            state.outdoor = new Ewma(tuning.outdoorFilterSeconds, -5.0);
            state.indoor = new Ewma(tuning.indoorFilterSeconds, tuning.roomTarget);
            state.indoorSlow = new Ewma(tuning.indoorSlowFilterSeconds, tuning.roomTarget);
            state.secondsSinceTargetChange = 1e6;
            HeatingController loop = made(tuning, state);
            ControlInputs inputs = inputs(30.0, 45.0, -5.0, 50.0);
            ControlOutput output = new ControlOutput();
            loop.out = output;

            loop.collectPoint(inputs, 30.0, 0.5, tuning.roomTarget,
                    tuning.roomTarget, 45.0, 50.0, output);
            assertEquals(30.0, state.secondsSteady, 0.0);
            assertTrue(output.flags.isEmpty());

            loop.collectPoint(inputs, 30.0, 0.5, tuning.roomTarget,
                    tuning.roomTarget, 45.0, 50.0, output);
            assertEquals(60.0, state.secondsSteady, 0.0);
            assertTrue(output.flags.contains("table_point"));
            assertEquals(30.0 / 3600.0, loop.points.hoursAt(-5.0, null), 1e-12);
            assertTrue(output.learning.get(Model.LEARN_TABLE).learning());
        }

        @Test
        @DisplayName("Nollställer väntan när innetemperaturen är utanför bandet")
        void resetsSteadyClockOffTarget() {
            Tuning tuning = new Tuning();
            LearnedState state = new LearnedState();
            state.secondsSteady = 900.0;
            state.outdoor = new Ewma(tuning.outdoorFilterSeconds, -5.0);
            state.secondsSinceTargetChange = 1e6;
            state.secondsOverTarget = tuning.learnOverTargetMaxSeconds;
            HeatingController loop = made(tuning, state);
            ControlOutput output = new ControlOutput();
            loop.out = output;

            loop.collectPoint(inputs(30.0, 45.0, -5.0, 50.0), 30.0, 0.5,
                    tuning.roomTarget + 1.0, tuning.roomTarget + 1.0, 45.0, 50.0, output);

            assertEquals(0.0, state.secondsSteady, 0.0);
            assertEquals("off_target", output.learning.get(Model.LEARN_TABLE).why());
            assertFalse(output.flags.contains("table_point"));
        }

        @Test
        @DisplayName("Beräknar om tabellens anpassning när intervallet gått")
        void refreshesFitAfterInterval() {
            Tuning tuning = new Tuning();
            tuning.tableFitSeconds = 60.0;
            LearnedState state = new LearnedState();
            HeatingController loop = made(tuning, state);
            loop.sinceFit = 0.0;
            loop.points.add(-10.0, 20.0, 0.0, 1.0, 10.0);
            loop.points.add(-10.0, 20.0, 0.0, 9.0, 10.0);
            loop.points.add(-10.0, 20.0, 0.0, 17.0, 10.0);

            loop.refreshTableFit(30.0);
            assertNull(loop.tableFit);

            loop.refreshTableFit(30.0);
            assertNotNull(loop.tableFit);
            assertEquals(1, loop.tableFit.used());
        }
    }

    @Nested
    class TheTableSteering {

        @Test
        @DisplayName("Flyttar lutningen högst ett dagssteg mot tabellen")
        void limitsDailySlopeStep() {
            Tuning tuning = new Tuning();
            tuning.tableNumberPerDay = 0.1;
            LearnedState state = new LearnedState();
            HeatingController loop = made(tuning, state);
            loop.tableFit = table(true, 1.2);
            double before = loop.effectiveSlope();
            double beforeNumber = Curve.evrNumber(before, tuning.roomTarget, tuning.designOutdoor);
            double goalNumber = Curve.evrNumber(loop.tableFit.slope(), tuning.roomTarget, tuning.designOutdoor);

            loop.steerTowardTable(86400.0);

            double after = loop.effectiveSlope();
            double afterNumber = Curve.evrNumber(after, tuning.roomTarget, tuning.designOutdoor);
            assertTrue(after > before);
            assertEquals(tuning.tableNumberPerDay, afterNumber - beforeNumber, 1e-9);
            assertTrue(afterNumber < goalNumber);
        }

        @Test
        @DisplayName("Flyttar inte kurvan när tiden är noll eller anpassningen inte styr")
        void doesNotSteerWithoutTimeOrSteerableFit() {
            Tuning tuning = new Tuning();
            LearnedState state = new LearnedState();
            HeatingController loop = made(tuning, state);
            loop.tableFit = table(true, 1.2);

            loop.steerTowardTable(0.0);
            assertEquals(0.0, state.slopeTrim, 0.0);

            loop.tableFit = table(false, 1.2);
            loop.steerTowardTable(86400.0);
            assertEquals(0.0, state.slopeTrim, 0.0);
        }
    }

    @Nested
    class TheGainLearner {

        @Test
        @DisplayName("Mäter förstärkningen ur stabila ventil- och tilloppsprov")
        void learnsGainFromRegression() {
            Tuning tuning = new Tuning();
            LearnedState state = new LearnedState();
            state.gainFit.add(10.0, 30.0, 3600.0);
            state.gainFit.add(50.0, 50.0, 3600.0);
            state.gainFit.add(90.0, 70.0, 3600.0);
            HeatingController loop = made(tuning, state);

            loop.learnGain(inputs(3600.0, 50.0, -5.0, 50.0), 3600.0, 50.0, 50.0);

            assertEquals(0.5, state.processGain, 1e-12);
            LearnerStatus status = loop.out.learning.get(Model.LEARN_GAIN);
            assertNotNull(status);
            assertTrue(status.learning());
            assertEquals("", status.why());
        }

        @Test
        @DisplayName("Avvisar ett prov när flödet inte följer börvärdet")
        void rejectsUnsettledFlow() {
            HeatingController loop = made(new Tuning(), new LearnedState());

            loop.learnGain(inputs(30.0, 40.0, -5.0, 50.0), 30.0, 45.0, 50.0);

            LearnerStatus status = loop.out.learning.get(Model.LEARN_GAIN);
            assertNotNull(status);
            assertFalse(status.learning());
            assertEquals("flow_off", status.why());
        }
    }

    @Nested
    class TheHouseBalance {

        /** A house watched this long, with twelve nights the night fit can read. Its own, not Houses' shared one. */
        static HouseModel nights(double hours) {
            HouseModel house = Teaching.teach(new HouseModel(), new WeatherHouse(), hours, Teaching::varied, 600.0,
                    null, 0.0, Houses::morningHeat, null);
            for (int i = 0; i < 12; i++) {
                double[] row = Thermal.nightRegressors(12.0 + 2.0 * i, (i % 3 - 1) * 0.03,
                        new double[]{5.0 * (i % 4), 0.0, 0.0});
                house.night().add(row, 6.0 + 0.4 * row[1] + (i % 2 == 0 ? 0.1 : -0.1), 1.0);
            }
            assertNotNull(house.nightBalance(21.0), "nätterna räcker för en balans");
            return house;
        }

        static HeatingController fitted(HouseModel house, Double shiftMin, Double shiftMax) {
            Tuning tuning = new Tuning();
            tuning.tableFitSeconds = 60.0;
            tuning.coastMinHours = 48.0;
            tuning.tableBalanceFromHouse = true;
            tuning.tableBalanceTrust = 100.0;
            if (shiftMin != null) {
                tuning.balanceShiftMin = shiftMin;
            }
            if (shiftMax != null) {
                tuning.balanceShiftMax = shiftMax;
            }
            HeatingController loop = new HeatingController(tuning, new LearnedState(), house, null, null, null);
            loop.out = new ControlOutput();
            loop.points.add(-10.0, 20.0, 0.0, 1.0, 10.0);
            loop.points.add(-10.0, 20.0, 0.0, 9.0, 10.0);
            loop.points.add(-10.0, 20.0, 0.0, 17.0, 10.0);
            loop.refreshTableFit(60.0);
            return loop;
        }

        @Test
        @DisplayName("Ett hus att lita på ger dygnets och nattens balans")
        void aTrustedHouseGivesItsBalances() {
            HeatingController loop = fitted(nights(600.0), null, null);

            assertNotNull(loop.houseBalance, "dygnets balans");
            assertNotNull(loop.houseNightBalance, "nattens balans");
            assertEquals(loop.house.balance(21.0), loop.houseBalance);
            assertEquals(loop.house.nightBalance(21.0), loop.houseNightBalance);
        }

        @Test
        @DisplayName("Ett hus med för lite data ger ingen balans, även om modellen har en")
        void aDistrustedHouseGivesNone() {
            HeatingController loop = fitted(nights(24.0), null, null);

            assertFalse(loop.distrust().isEmpty(), "ett dygn räcker inte");
            assertNull(loop.houseBalance);
            assertNull(loop.houseNightBalance);
        }

        @Test
        @DisplayName("Anpassningen får husets balans, inom balansens gränser räknade från rumsmålet")
        void theFitUsesTheBalanceWithinItsLimits() {
            HouseModel house = nights(600.0);
            double shift = house.nightBalance(21.0).outdoor() - 21.0;

            assertClose(21.0 + shift + 2.0,
                    fitted(house, shift + 2.0, shift + 5.0).tableFit.balance(), "nedre gränsen");
            assertClose(21.0 + shift - 2.0,
                    fitted(house, shift - 5.0, shift - 2.0).tableFit.balance(), "övre gränsen");
        }

        @Test
        @DisplayName("Medelfelet får vara exakt så stort som tilliten, och halva dygnet ger halva steget")
        void trustIsInclusiveAndTheStepFollowsTheTime() {
            Tuning tuning = new Tuning();
            tuning.tableBalanceFromHouse = true;
            tuning.tableBalanceTrust = 2.0;
            tuning.tableBalancePerDay = 0.5;
            LearnedState state = new LearnedState();
            HeatingController loop = made(tuning, state);
            loop.tableFit = table(true, 1.0);
            loop.houseNightBalance = new Balance(15.0, 2.0);

            assertTrue(loop.houseBalanceSteers());
            loop.steerTowardTable(43200.0);

            assertClose(-0.25, state.balanceShift, "ett halvt dygn mot -6");
        }
    }

    @Nested
    class TheExactLimits {

        @Test
        @DisplayName("Tabellen lyfter inte lutningen över slope_max och rör ingenting när tiden står still")
        void steeringLimits() {
            Tuning tuning = new Tuning();
            tuning.curveSlope = 1.875;
            tuning.slopeMax = 2.0;
            tuning.tableNumberPerDay = 1000.0;
            LearnedState state = new LearnedState();
            HeatingController loop = made(tuning, state);
            loop.tableFit = new CurveFit(5.0, 21.0, 1.0, -17.0, 3, List.of(), List.of(-17.0, -13.0, -9.0));

            loop.steerTowardTable(0.0);
            assertNull(state.bend, "ingen tid, ingen böj");

            loop.steerTowardTable(86400.0);
            assertClose(0.125, state.slopeTrim, "stopp vid slope_max");
        }

        @Test
        @DisplayName("Exakt på bandet runt målet lärs deltats skala")
        void theColdGuardIsInclusive() {
            Tuning tuning = new Tuning();
            tuning.deltaSettleSeconds = 0.0;
            tuning.deltaColdGuard = 0.25;
            LearnedState state = new LearnedState();
            state.deltaFilter = new Ewma(tuning.deltaFilterSeconds, 6.0);
            HeatingController loop = made(tuning, state);
            ControlInputs input = inputs(30.0, 45.0, -5.0, 50.0);
            input.ret = 39.0;

            loop.calibrateExpectedDelta(input, 0.5, 21.25, 30.0);

            assertTrue(loop.out.learning.get(Model.LEARN_DELTA).learning());
        }

        @Test
        @DisplayName("Exakt på inne- och utebanden är huset stilla nog för en punkt")
        void theSteadyBandsAreInclusive() {
            Tuning tuning = new Tuning();
            tuning.tableSteadySeconds = 30.0;
            tuning.tableIndoorBand = 0.5;
            tuning.tableIndoorTrend = 0.125;
            tuning.tableOutdoorTrend = 2.0;
            LearnedState state = new LearnedState();
            state.outdoor = new Ewma(tuning.outdoorFilterSeconds, -5.0);
            state.secondsSinceTargetChange = 1e6;
            HeatingController loop = made(tuning, state);

            loop.collectPoint(inputs(30.0, 45.0, -7.0, 50.0), 30.0, 0.5, 20.625, 20.5, 45.0, 50.0, loop.out);

            assertEquals("", loop.out.learning.get(Model.LEARN_TABLE).why());
            assertTrue(loop.out.flags.contains("table_point"));
        }

        @Test
        @DisplayName("Förstärkningen lärs exakt en grad från börvärdet och exakt när väntan är slut")
        void theGainLimitsAreInclusive() {
            Tuning tuning = new Tuning();
            tuning.learnAfterOverrideSeconds = 100.0;
            LearnedState state = new LearnedState();
            state.secondsSinceSweep = 100.0;
            state.secondsSinceOff = 100.0;
            HeatingController loop = made(tuning, state);

            loop.learnGain(inputs(30.0, 44.0, -5.0, 50.0), 30.0, 45.0, 50.0);

            assertEquals("", loop.out.learning.get(Model.LEARN_GAIN).why());
            assertTrue(loop.out.learning.get(Model.LEARN_GAIN).learning());

            ControlInputs warming = inputs(30.0, 45.0, -5.0, 50.0);
            warming.ret = 30.0;
            warming.boiler = 30.0 + loop.valveMap.getMinLift();
            loop.learnGain(warming, 30.0, 45.0, 50.0);
            assertEquals("map_unknown", loop.out.learning.get(Model.LEARN_GAIN).why(),
                    "exakt minsta lyftet räcker; kartan är tom");
        }
    }

    @Nested
    @Tag("python")
    class SameAsPython {

        static void said(ControlOutput out, String key, String learning, String why, String value, String name) {
            LearnerStatus status = out.learning.get(key);
            assertNotNull(status, name + ": status");
            assertEquals(bool(learning), status.learning(), name + ": learning");
            assertEquals(why == null ? "" : why, status.why(), name + ": why");
            assertClose(number(value), status.number(), name + ": value");
        }

        static void addPoints(PointTable points, String encoded) {
            if (encoded == null || encoded.isEmpty()) {
                return;
            }
            for (String item : encoded.split("\\|", -1)) {
                String[] fields = item.split(",", -1);
                points.add(required(fields[0]), required(fields[1]), number(fields[2]), number(fields[3]),
                        required(fields[4]));
            }
        }

        @ParameterizedTest
        @CsvFileSource(resources = "/delta_calibration.csv", delimiter = ';', numLinesToSkip = 1, nullValues = "",
                ignoreLeadingAndTrailingWhitespace = false, maxCharsPerColumn = 65536)
        void sameDeltaCalibration(String name, String tuningCell, String settled, String deltaRead,
                                  String indoorSlow, String demand, String dt, String flow, String ret,
                                  String scaleAfter, String learning, String why, String value) {
            Tuning tuning = tuning(tuningCell);
            LearnedState state = new LearnedState();
            state.secondsSettled = required(settled);
            state.deltaFilter = new Ewma(tuning.deltaFilterSeconds, number(deltaRead));
            HeatingController loop = made(tuning, state);
            ControlInputs input = inputs(required(dt), number(flow), -5.0, null);
            input.ret = number(ret);

            loop.calibrateExpectedDelta(input, required(demand), required(indoorSlow), required(dt));

            assertClose(number(scaleAfter), state.deltaScale.value(), name + ": scale");
            said(loop.out, Model.LEARN_DELTA, learning, why, value, name);
        }

        @ParameterizedTest
        @CsvFileSource(resources = "/table_rules.csv", delimiter = ';', numLinesToSkip = 1, nullValues = "",
                ignoreLeadingAndTrailingWhitespace = false, maxCharsPerColumn = 65536)
        void sameTableRules(String name, String tuningCell, String red, String green,
                            String spread, String sectors, String sectorHours) {
            HeatingController loop = made(tuning(tuningCell), new LearnedState());

            Rules rules = loop.tableRules();

            assertEquals(required(red), rules.redHours(), name + ": red");
            assertEquals(required(green), rules.greenHours(), name + ": green");
            assertEquals(required(spread), rules.greenSpread(), name + ": spread");
            assertEquals(Integer.parseInt(sectors), rules.greenSectors(), name + ": sectors");
            assertEquals(required(sectorHours), rules.sectorHours(), name + ": sector hours");
        }

        @ParameterizedTest
        @CsvFileSource(resources = "/table_bins.csv", delimiter = ';', numLinesToSkip = 1, nullValues = "",
                ignoreLeadingAndTrailingWhitespace = false, maxCharsPerColumn = 65536)
        void sameTableBins(String name, String tuningCell, String pointOps, String expectedBins) {
            HeatingController loop = made(tuning(tuningCell), new LearnedState());
            addPoints(loop.points, pointOps);

            List<Bin> bins = loop.tableBins();
            String[] expected = expectedBins == null || expectedBins.isEmpty()
                    ? new String[0] : expectedBins.split("\\|", -1);
            assertEquals(expected.length, bins.size(), name + ": bin count");
            for (int i = 0; i < expected.length; i++) {
                String[] fields = expected[i].split(",", -1);
                Bin bin = bins.get(i);
                assertClose(required(fields[0]), bin.outdoor(), name + ": outdoor " + i);
                assertClose(required(fields[1]), bin.need(), name + ": need " + i);
                assertClose(required(fields[2]), bin.hours(), name + ": hours " + i);
                assertClose(required(fields[3]), bin.spread(), name + ": spread " + i);
                assertEquals(Integer.parseInt(fields[4]), bin.sectors(), name + ": sectors " + i);
                assertClose(required(fields[5]), bin.wind(), name + ": wind " + i);
                assertClose(required(fields[6]), bin.age(), name + ": age " + i);
                assertEquals(fields[7], bin.status().name().toLowerCase(Locale.ROOT), name + ": status " + i);
                assertClose(required(fields[8]), bin.weight(), name + ": weight " + i);
            }
        }

        @ParameterizedTest
        @CsvFileSource(resources = "/collect_point.csv", delimiter = ';', numLinesToSkip = 1, nullValues = "",
                ignoreLeadingAndTrailingWhitespace = false, maxCharsPerColumn = 65536)
        void sameCollectedPoint(String name, String tuningCell, String steadyBefore, String outdoorMean,
                                String indoor, String indoorSlow, String dt, String demand, String flow,
                                String position, String outdoor, String steadyAfter, String learning, String why,
                                String value, String hoursAt, String collected) {
            Tuning tuning = tuning(tuningCell);
            LearnedState state = new LearnedState();
            state.secondsSteady = required(steadyBefore);
            state.outdoor = new Ewma(tuning.outdoorFilterSeconds, number(outdoorMean));
            state.secondsSinceSun = 1e6;
            state.secondsSinceTargetChange = 1e6;
            HeatingController loop = made(tuning, state);
            ControlInputs input = inputs(required(dt), number(flow), number(outdoor), number(position));
            input.hour = 1.0;
            ControlOutput out = new ControlOutput();
            loop.out = out;

            loop.collectPoint(input, required(dt), required(demand), number(indoor), number(indoorSlow),
                    required(flow), required(position), out);

            assertEquals(required(steadyAfter), state.secondsSteady, name + ": steady");
            assertClose(number(hoursAt), loop.points.hoursAt(required(outdoorMean), 1.0), name + ": hours at");
            assertEquals(bool(collected), out.flags.contains("table_point"), name + ": collected flag");
            said(out, Model.LEARN_TABLE, learning, why, value, name);
        }

        @ParameterizedTest
        @CsvFileSource(resources = "/refresh_table_fit.csv", delimiter = ';', numLinesToSkip = 1, nullValues = "",
                ignoreLeadingAndTrailingWhitespace = false, maxCharsPerColumn = 65536)
        void sameTableFitRefresh(String name, String tuningCell, String pointOps, String dt,
                                 String sinceFit, String hasFit, String slope, String balance,
                                 String curvature, String coldestGreen, String used, String steerable) {
            HeatingController loop = made(tuning(tuningCell), new LearnedState());
            addPoints(loop.points, pointOps);
            if ("not_due".equals(name)) {
                loop.sinceFit = 0.0;
            }

            loop.refreshTableFit(required(dt));

            assertEquals(required(sinceFit), loop.sinceFit, name + ": fit timer");
            assertEquals(bool(hasFit), loop.tableFit != null, name + ": fit exists");
            if (loop.tableFit != null) {
                assertClose(number(slope), loop.tableFit.slope(), name + ": slope");
                assertClose(number(balance), loop.tableFit.balance(), name + ": balance");
                assertClose(number(curvature), loop.tableFit.curvature(), name + ": curvature");
                assertClose(number(coldestGreen), loop.tableFit.coldestGreen(), name + ": coldest green");
                assertEquals(Integer.parseInt(used), loop.tableFit.used(), name + ": used");
                assertEquals(bool(steerable), loop.tableFit.steerable(), name + ": steerable");
            }
        }

        @ParameterizedTest
        @CsvFileSource(resources = "/steer_toward_table.csv", delimiter = ';', numLinesToSkip = 1, nullValues = "",
                ignoreLeadingAndTrailingWhitespace = false, maxCharsPerColumn = 65536)
        void sameTableSteering(String name, String tuningCell, String balanceShiftBefore, String slopeTrimBefore,
                               String bendBefore, String fitSlope, String fitCurvature, String steerable,
                               String nightBalance, String nightError, String dt, String houseSteers,
                               String balanceShiftAfter, String slopeTrimAfter, String bendAfter) {
            Tuning tuning = tuning(tuningCell);
            LearnedState state = new LearnedState();
            state.balanceShift = required(balanceShiftBefore);
            state.slopeTrim = required(slopeTrimBefore);
            state.bend = number(bendBefore);
            HeatingController loop = made(tuning, state);
            loop.tableFit = table(bool(steerable), required(fitSlope));
            if (number(fitCurvature) != null) {
                loop.tableFit = new CurveFit(required(fitSlope), tuning.roomTarget, required(fitCurvature),
                        -17.0, bool(steerable) ? 3 : 0, List.of(), bool(steerable) ? List.of(-17.0, -13.0, -9.0) : List.of());
            }
            if (nightBalance != null) {
                loop.houseNightBalance = new Balance(required(nightBalance), required(nightError));
            }

            assertEquals(bool(houseSteers), loop.houseBalanceSteers(), name + ": house balance gate");
            loop.steerTowardTable(required(dt));

            assertClose(required(balanceShiftAfter), state.balanceShift, name + ": balance shift");
            assertClose(required(slopeTrimAfter), state.slopeTrim, name + ": slope trim");
            assertClose(number(bendAfter), state.bend, name + ": bend");
        }

        @ParameterizedTest
        @CsvFileSource(resources = "/learn_gain.csv", delimiter = ';', numLinesToSkip = 1, nullValues = "",
                ignoreLeadingAndTrailingWhitespace = false, maxCharsPerColumn = 65536)
        void sameGainLearner(String name, String tuningCell, String stateCell, String flow, String flowSetpoint,
                             String position, String boiler, String ret, String boilerFailing, String sweeping,
                             String setup, String gainFitAfter, String processGain, String learning,
                             String why, String value) {
            Tuning tuning = tuning(tuningCell);
            LearnedState state = LearnedState.fromDict(dict(stateCell), tuning);
            HeatingController loop = made(tuning, state);
            if ("known".equals(setup)) {
                loop.valveMap = new ValveMap();
                for (double measured : List.of(20.0, 25.0, 30.0)) {
                    double sampleFlow = 30.0 + measured * 0.02 * 40.0;
                    loop.valveMap.observe(measured, sampleFlow, 30.0, 70.0, 30.0);
                    for (int i = 0; i < 79; i++) {
                        loop.valveMap.observe(measured, sampleFlow, 30.0, 70.0, 30.0);
                    }
                }
            }
            if ("regression".equals(setup)) {
                for (double[] sample : List.of(new double[]{10.0, 30.0}, new double[]{50.0, 50.0},
                        new double[]{90.0, 70.0})) {
                    state.gainFit.add(sample[0], sample[1], 3600.0);
                }
            }
            ControlInputs input = inputs(3600.0, number(flow), -5.0, number(position));
            input.boiler = number(boiler);
            input.ret = number(ret);
            input.boilerFailing = bool(boilerFailing);
            input.sweeping = bool(sweeping);

            loop.learnGain(input, 3600.0, required(flowSetpoint), number(position));

            assertSameDict(dict(gainFitAfter), state.gainFit.asDict(), name + ": gain fit");
            assertClose(required(processGain), state.processGain, name + ": process gain");
            said(loop.out, Model.LEARN_GAIN, learning, why, value, name);
        }
    }
}
