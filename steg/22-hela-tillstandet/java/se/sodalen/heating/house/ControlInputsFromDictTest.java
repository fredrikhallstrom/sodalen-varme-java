package se.sodalen.heating.house;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

class ControlInputsFromDictTest {

    private static ControlInputs read(Map<String, Object> data) {
        ControlInputs inputs = ControlInputs.fromDict(data);
        assertNotNull(inputs, "ControlInputs.fromDict svarade null");
        return inputs;
    }

    private static Map<String, Object> with(String key, Object value) {
        Map<String, Object> data = new HashMap<>();
        data.put("dt", 30.0);
        data.put(key, value);
        return data;
    }

    @Nested
    class TheSensor {

        @Test
        void readsEveryField() {
            Map<String, Object> data = Map.of("key", "vind", "temperature", 22.5, "role", "ceiling", "weight", 0.5,
                    "offset", -0.4, "stratification", 0.06, "max_age", 900, "active", false, "featured", true);

            assertEquals(new SensorReading("vind", 22.5, "ceiling", 0.5, -0.4, 0.06, 900.0, false, true),
                    SensorReading.fromDict(data));
        }

        @Test
        void whatIsMissingHasItsDefault() {
            assertEquals(new SensorReading("hall", 21.0),
                    SensorReading.fromDict(Map.of("key", "hall", "temperature", 21.0)),
                    "ett rum med vikt 1 som räknas med");
        }

        @Test
        void aSilentSensorHasNoTemperature() {
            Map<String, Object> data = new HashMap<>();
            data.put("key", "hall");
            data.put("temperature", null);

            assertEquals(new SensorReading("hall", null), SensorReading.fromDict(data));
        }
    }

    @Nested
    class TheMeasurements {

        @Test
        void readsEveryNumber() {
            Map<String, Object> data = new HashMap<>();
            data.put("dt", 30);
            data.put("flow", 45.5);
            data.put("ret", 38.5);
            data.put("outdoor", -5.5);
            data.put("position", 31.0);
            data.put("wind", 4.0);
            data.put("wind_bearing", 270.0);
            data.put("sun_elevation", 12.5);
            data.put("cloud", 60.0);
            data.put("sunlight", 0.25);
            data.put("hour", 13.5);
            data.put("boiler", 71.0);
            data.put("boiler_limit", 45.0);
            data.put("since_failsafe", 120.0);
            ControlInputs inputs = read(data);

            assertEquals(30.0, inputs.dt);
            assertEquals(45.5, inputs.flow);
            assertEquals(38.5, inputs.ret);
            assertEquals(-5.5, inputs.outdoor);
            assertEquals(31.0, inputs.position);
            assertEquals(4.0, inputs.wind);
            assertEquals(270.0, inputs.windBearing);
            assertEquals(12.5, inputs.sunElevation);
            assertEquals(60.0, inputs.cloud);
            assertEquals(0.25, inputs.sunlight);
            assertEquals(13.5, inputs.hour);
            assertEquals(71.0, inputs.boiler);
            assertEquals(45.0, inputs.boilerLimit);
            assertEquals(120.0, inputs.sinceFailsafe);
        }

        @Test
        void whatIsMissingStaysNull() {
            ControlInputs inputs = read(with("flow", null));

            assertNull(inputs.flow);
            assertNull(inputs.outdoor);
            assertNull(inputs.boiler);
            assertNull(inputs.sinceFailsafe);
        }

        @Test
        void readsTheSensors() {
            ControlInputs inputs = read(with("indoor", List.of(
                    Map.of("key", "hall", "temperature", 21.0),
                    Map.of("key", "vind", "temperature", 22.0, "active", false))));

            assertEquals(2, inputs.indoor.size());
            assertEquals("hall", inputs.indoor.getFirst().key());
            assertFalse(inputs.indoor.get(1).active());
        }
    }

    @Nested
    class TheSwitches {

        @Test
        void readsEachOnItsOwn() {
            assertTrue(read(with("override_active", true)).overrideActive);
            assertTrue(read(with("target_changed", true)).targetChanged);
            assertFalse(read(with("heating_enabled", false)).heatingEnabled);
            assertTrue(read(with("hot_water", true)).hotWater);
            assertTrue(read(with("boiler_failing", true)).boilerFailing);
            assertTrue(read(with("sweeping", true)).sweeping);
            assertEquals("valve", read(with("emergency", "valve")).emergency);
        }

        @Test
        void whatIsMissingIsOrdinaryRunning() {
            ControlInputs inputs = read(with("flow", 45.0));

            assertTrue(inputs.heatingEnabled, "värmen är på om inget annat sägs");
            assertFalse(inputs.overrideActive);
            assertFalse(inputs.targetChanged);
            assertFalse(inputs.hotWater);
            assertFalse(inputs.boilerFailing);
            assertFalse(inputs.sweeping);
            assertEquals("", inputs.emergency);
        }
    }

    @Nested
    class TheForecast {

        @Test
        void readsTheWeatherAhead() {
            Map<String, Object> calm = new HashMap<>();
            calm.put("outdoor", -3.0);
            calm.put("wind", null);
            calm.put("bearing", null);
            calm.put("sun", 0.0);
            calm.put("hour", null);
            ControlInputs inputs = read(with("forecast", List.of(
                    List.of(0.0, Map.of("outdoor", -4.0, "wind", 3.0, "bearing", 180.0, "sun", 0.25, "hour", 13.0)),
                    List.of(1.0, calm))));

            assertEquals(List.of(
                    new Forecast(0.0, new Conditions(-4.0, 3.0, 180.0, 0.25, 13.0)),
                    new Forecast(1.0, new Conditions(-3.0, null, null, 0.0, null))), inputs.forecast);
        }

        @Test
        void noForecastIsAnEmptyList() {
            assertTrue(read(with("flow", 45.0)).forecast.isEmpty());
        }
    }
}
