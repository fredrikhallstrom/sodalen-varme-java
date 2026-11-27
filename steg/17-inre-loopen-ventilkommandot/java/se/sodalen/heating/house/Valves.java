package se.sodalen.heating.house;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.fail;
import static se.sodalen.heating.house.Stored.bool;
import static se.sodalen.heating.house.Stored.number;
import static se.sodalen.heating.house.Stored.required;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;
import se.sodalen.heating.valve.ValveMap;

/**
 * The valve maps of step 17: the helpers of tests/test_valvemap.py
 * (hold, linear_valve, todays_valve, measured_valve, valve_of_the_15th)
 * for the hand tests, and the same maps played from valve_maps.csv for the
 * comparison with Python.
 *
 * <p>A new map every call: observe() and score() change a map, and
 * shadowValveMap() calls both. The recipes are small, so playing one again
 * is quick; only the rows of valve_maps.csv are kept.
 */
final class Valves {

    static final String HEADER = "name;horizon_seconds;settle_seconds;min_lift;min_band_seconds;segments;filled";

    /** valve_maps.csv, read once: name -> its row. */
    private static Map<String, String[]> rows;

    private Valves() {
    }

    /** hold(): keep the valve still for a while, as the loop would, one reading every 30 s. */
    static void hold(ValveMap valve, double position, double flow, double ret, double boiler, double seconds) {
        for (int i = 0; i < (int) (seconds / 30.0); i++) {
            valve.observe(position, flow, ret, boiler, 30.0);
        }
    }

    /** With the return at 25 and the boiler at 75: 50 K of lift. */
    static void hold(ValveMap valve, double position, double share, double seconds) {
        hold(valve, position, 25.0 + share * 50.0, 25.0, 75.0, seconds);
    }

    /** linear_valve(share_per_percent, bands=range(from, to + 5, 5), seconds). */
    static ValveMap linear(double sharePerPercent, int from, int to, double seconds) {
        ValveMap valve = new ValveMap();
        for (int position = from; position <= to; position += 5) {
            hold(valve, position, sharePerPercent * position, seconds);
        }
        return valve;
    }

    private static ValveMap shares(double[] shares, double seconds) {
        ValveMap valve = new ValveMap();
        for (int i = 0; i < shares.length; i++) {
            hold(valve, 5.0 * i, shares[i], seconds);
        }
        return valve;
    }

    /** linjar: linear_valve(), bands 10-50 %, 1 % of boiler water per percent. */
    static ValveMap linjar() {
        return linear(0.01, 10, 50, 3600.0);
    }

    /** dagens: todays_valve(), the map on 2026-10-13. */
    static ValveMap dagens() {
        return shares(new double[] {0.004, 0.022, 0.029, 0.037, 0.057, 0.088, 0.144, 0.204, 0.296, 0.347, 0.413},
                3600.0);
    }

    /** matt: measured_valve(), the valve as measured by 2026-10-08, thin at 25-35 %. */
    static ValveMap matt() {
        double[][] readings = {{0, 0.004, 7200}, {5, 0.007, 2400}, {10, 0.016, 3600}, {15, 0.032, 3600},
                {20, 0.062, 3600}, {25, 0.089, 600}, {30, 0.138, 600}, {35, 0.188, 900}};
        ValveMap valve = new ValveMap();
        for (double[] r : readings) {
            hold(valve, r[0], r[1], r[2] + 300.0);
        }
        return valve;
    }

    /** femtonde: valve_of_the_15th(), flat from 5 to 15 % and steep either side. */
    static ValveMap femtonde() {
        return shares(new double[] {0.004, 0.035, 0.037, 0.043, 0.063, 0.087, 0.144, 0.204, 0.296, 0.347, 0.413},
                3600.0);
    }

    /** hog: linear_valve(bands=range(60, 85, 5)), a map that has not been below 60 %. */
    static ValveMap hog() {
        return linear(0.01, 60, 80, 3600.0);
    }

    /** brant: linear_valve(0.001, bands=range(0, 55, 5)), nearly flat, so the gain scale tops out. */
    static ValveMap brant() {
        return linear(0.001, 0, 50, 3600.0);
    }

    /** prior: ValveMap() with fill_prior(), the line share = position / 100. */
    static ValveMap prior() {
        ValveMap valve = new ValveMap();
        valve.fillPrior();
        return valve;
    }

    /** tom: ValveMap() untouched. */
    static ValveMap tom() {
        return new ValveMap();
    }

    /** mattprior: measured_valve() with fill_prior(). */
    static ValveMap mattprior() {
        ValveMap valve = matt();
        valve.fillPrior();
        return valve;
    }

    /** The Java recipe by its name in valve_maps.csv. */
    static ValveMap recipe(String name) {
        Map<String, Supplier<ValveMap>> recipes = Map.of("linjar", Valves::linjar, "dagens", Valves::dagens,
                "matt", Valves::matt, "femtonde", Valves::femtonde, "hog", Valves::hog, "brant", Valves::brant,
                "prior", Valves::prior, "tom", Valves::tom, "mattprior", Valves::mattprior);
        Supplier<ValveMap> made = recipes.get(name);
        assertNotNull(made, "no Java recipe called " + name);
        return made.get();
    }

    /** A fresh map played from its row in valve_maps.csv, the observe calls Python made. */
    static ValveMap copy(String name) {
        String[] row = row(name);
        ValveMap valve = new ValveMap(required(row[1]), required(row[2]), required(row[3]), required(row[4]));
        replay(valve, row[5]);
        if (bool(row[6])) {
            valve.fillPrior();
        }
        return valve;
    }

    /** Step 4's segments, "position,flow,ret,boiler,dt,count|...": the same reading count times. */
    static void replay(ValveMap valve, String segments) {
        if (segments == null || segments.isEmpty()) {
            return;
        }
        for (String segment : segments.split("\\|", -1)) {
            String[] s = segment.split(",", -1);
            assertEquals(6, s.length, "a segment is position,flow,ret,boiler,dt,count: " + segment);
            int count = Integer.parseInt(s[5]);
            for (int i = 0; i < count; i++) {
                valve.observe(number(s[0]), number(s[1]), number(s[2]), number(s[3]), required(s[4]));
            }
        }
    }

    private static synchronized String[] row(String name) {
        if (rows == null) {
            rows = read();
        }
        String[] row = rows.get(name);
        assertNotNull(row, "no recipe in valve_maps.csv called " + name);
        return row;
    }

    private static Map<String, String[]> read() {
        Map<String, String[]> read = new HashMap<>();
        try (InputStream in = Valves.class.getResourceAsStream("/valve_maps.csv")) {
            assertNotNull(in, "valve_maps.csv");
            BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            assertEquals(HEADER, reader.readLine(), "the header of valve_maps.csv");
            for (String line = reader.readLine(); line != null; line = reader.readLine()) {
                if (line.isEmpty()) {
                    continue;
                }
                String[] cells = line.split(";", -1);
                assertEquals(7, cells.length, HEADER);
                read.put(cells[0], cells);
            }
        } catch (IOException e) {
            fail("valve_maps.csv: " + e);
        }
        return read;
    }
}
