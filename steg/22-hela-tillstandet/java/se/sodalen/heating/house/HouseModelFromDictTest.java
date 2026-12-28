package se.sodalen.heating.house;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import se.sodalen.heating.estimate.MultiRegression;

class HouseModelFromDictTest {

    private static final double HORIZON = 20.0 * 24.0 * 3600.0;

    /** A fit that has seen twenty samples: enough to answer, and falling, so that its floors have to hold. */
    private static MultiRegression taught(MultiRegression fit, int size, double scale) {
        for (int sample = 0; sample < 20; sample++) {
            double[] x = new double[size];
            for (int i = 0; i < size; i++) {
                x[i] = scale + Math.abs(Math.sin((i + 1.0) * (sample + 1.0)));
            }
            fit.add(x, scale - x[0] - 0.5 * x[size - 1], 600.0);
        }
        return fit;
    }

    private static Map<String, Object> stored() {
        Map<String, Object> data = new HashMap<>();
        data.put("fit", taught(Thermal.houseFit(HORIZON), Thermal.REGRESSORS, 0.1).asDict());
        data.put("steady", taught(Thermal.steadyFit(HORIZON), Thermal.STEADY_REGRESSORS, 0.2).asDict());
        data.put("night", taught(Thermal.nightFit(HORIZON), Thermal.NIGHT_REGRESSORS, 0.3).asDict());
        data.put("window", List.of(300.0, 1.0, 2.0, 3.0, 4.0, 5.0, 6.0));
        data.put("day", List.of(
                List.of(600.0, 1.0, 2.0, 3.0, 4.0, 5.0, 6.0, 21.0),
                List.of(600.0, 10.0, 20.0, 30.0, 40.0, 50.0, 60.0, 20.5)));
        data.put("since_steady", 1200.0);
        data.put("stretch", List.of(7.0, 6.0, 5.0, 4.0, 3.0, 2.0, 20.75));
        data.put("last_indoor", 20.9);
        data.put("seconds_since_sample", 300.0);
        data.put("observed_hours", 52.5);
        data.put("sun", "windows_kw_m2");
        return data;
    }

    private static HouseModel restored(Map<String, Object> data) {
        HouseModel house = HouseModel.fromDict(data, HORIZON);
        assertNotNull(house, "HouseModel.fromDict svarade null");
        return house;
    }

    @Nested
    class TheFits {

        @Test
        void eachFitGetsItsOwnNumbers() {
            Map<String, Object> data = stored();
            HouseModel house = restored(data);

            Stored.assertSameDict(Parts.of(data, "fit"), house.fit().asDict(), "fit");
            Stored.assertSameDict(Parts.of(data, "steady"), house.steady().asDict(), "steady");
            Stored.assertSameDict(Parts.of(data, "night"), house.night().asDict(), "night");
        }

        @Test
        void theyKeepTheirPriorsAndFloors() {
            HouseModel house = restored(stored());

            assertNotNull(house.fit().coefficients(), "driften har lärt sig nog för att svara");
            assertArrayEquals(taught(Thermal.houseFit(HORIZON), Thermal.REGRESSORS, 0.1).coefficients(),
                    house.fit().coefficients(), 1e-9, "driften");
            assertArrayEquals(taught(Thermal.steadyFit(HORIZON), Thermal.STEADY_REGRESSORS, 0.2).coefficients(),
                    house.steady().coefficients(), 1e-9, "balansen");
            assertArrayEquals(taught(Thermal.nightFit(HORIZON), Thermal.NIGHT_REGRESSORS, 0.3).coefficients(),
                    house.night().coefficients(), 1e-9, "natten");
        }
    }

    @Nested
    class TheSums {

        @Test
        void readsTheWindowAndTheStretch() {
            HouseModel house = restored(stored());

            assertArrayEquals(new double[] {300.0, 1.0, 2.0, 3.0, 4.0, 5.0, 6.0}, house.window());
            assertArrayEquals(new double[] {7.0, 6.0, 5.0, 4.0, 3.0, 2.0, 20.75}, house.stretch());
        }

        @Test
        void addsUpTheDay() {
            HouseModel house = restored(stored());

            assertEquals(2, house.day().size());
            assertArrayEquals(new double[] {600.0, 10.0, 20.0, 30.0, 40.0, 50.0, 60.0, 20.5}, house.day().get(1));
            assertArrayEquals(new double[] {1200.0, 11.0, 22.0, 33.0, 44.0, 55.0, 66.0}, house.dayTotals(),
                    "summorna sparas inte: räkna ihop de sju första ur varje intervall");
        }
    }

    @Nested
    class TheClocks {

        @Test
        void readsTheClocks() {
            HouseModel house = restored(stored());

            assertEquals(1200.0, house.sinceSteady());
            assertEquals(300.0, house.secondsSinceSample());
            assertEquals(20.9, house.lastIndoor());
            assertEquals(52.5, house.observedHours());
        }

        @Test
        void noLastIndoorStaysNull() {
            Map<String, Object> data = stored();
            data.put("last_indoor", null);

            assertNull(restored(data).lastIndoor(), "null, inte 0 grader");
        }

        @Test
        void hoursWithoutAFitCountForNothing() {
            Map<String, Object> data = stored();
            data.remove("fit");

            assertEquals(0.0, restored(data).observedHours());
        }
    }

    @Nested
    class WhatIsMissing {

        @Test
        void nothingStoredIsANewHouse() {
            HouseModel house = restored(new HashMap<>());

            assertEquals(0.0, house.fit().weight());
            assertArrayEquals(new double[7], house.window());
            assertArrayEquals(new double[7], house.dayTotals());
            assertArrayEquals(new double[7], house.stretch());
            assertTrue(house.day().isEmpty());
            assertNull(house.lastIndoor());
        }

        @Test
        void aNewHouseCanStartLearning() {
            HouseModel house = restored(new HashMap<>());

            house.observe(21.0, new Conditions(-5.0), 5.0, 600.0, 600.0);
            house.observe(20.9, new Conditions(-5.0), 5.0, 600.0, 600.0);

            assertEquals(1, house.day().size(), "dygnet ska gå att fylla på");
        }
    }

    private static final class Parts {
        @SuppressWarnings("unchecked")
        static Map<String, Object> of(Map<String, Object> data, String key) {
            return (Map<String, Object>) data.get(key);
        }
    }
}
