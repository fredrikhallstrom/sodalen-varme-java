package se.sodalen.heating.shadow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ShadowSettingsTest {

    private static Map<String, String> environment() {
        Map<String, String> environment = new HashMap<>();
        environment.put("HA_URL", "http://127.0.0.1:8123");
        environment.put("HA_TOKEN", "test-only-token");
        environment.put("HA_CIRCUIT", "Huset");
        environment.put("SHADOW_PORT", "9001");
        return environment;
    }

    private static ShadowSettings read(Map<String, String> environment) {
        ShadowSettings settings = ShadowSettings.fromEnvironment(environment);
        assertNotNull(settings, "ShadowSettings.fromEnvironment svarade null");
        return settings;
    }

    private static String refusal(Map<String, String> environment) {
        String message = assertThrows(IllegalArgumentException.class,
                () -> ShadowSettings.fromEnvironment(environment)).getMessage();
        assertNotNull(message, "felet ska ha en text");
        return message;
    }

    @Nested
    class TheEnvironment {

        @Test
        void readsEverySetting() {
            ShadowSettings settings = read(environment());

            assertEquals(URI.create("http://127.0.0.1:8123"), settings.homeAssistant());
            assertEquals("test-only-token", settings.token());
            assertEquals("Huset", settings.circuit());
            assertEquals(9001, settings.port());
        }

        @Test
        void thePortHasADefault() {
            Map<String, String> environment = environment();
            environment.remove("SHADOW_PORT");

            assertEquals(8090, read(environment).port());
        }
    }

    @Nested
    class WhatIsWrong {

        @ParameterizedTest(name = "{0} saknas")
        @ValueSource(strings = {"HA_URL", "HA_TOKEN", "HA_CIRCUIT"})
        void namesWhatIsMissing(String name) {
            Map<String, String> environment = environment();
            environment.remove(name);

            assertTrue(refusal(environment).contains(name), "felet ska säga vilken variabel det gäller");
        }

        @ParameterizedTest(name = "{0} är tom")
        @ValueSource(strings = {"HA_URL", "HA_TOKEN", "HA_CIRCUIT"})
        void blankIsAlsoMissing(String name) {
            Map<String, String> environment = environment();
            environment.put(name, " ");

            assertTrue(refusal(environment).contains(name), "felet ska säga vilken variabel det gäller");
        }

        @ParameterizedTest(name = "porten {0}")
        @ValueSource(strings = {"hej", "-1", "65536"})
        void aPortMustBeAPort(String port) {
            Map<String, String> environment = environment();
            environment.put("SHADOW_PORT", port);

            assertTrue(refusal(environment).contains("SHADOW_PORT"), "felet ska säga vilken variabel det gäller");
        }
    }

    @Nested
    class TheSecret {

        @Test
        void theTokenIsNotPrinted() {
            String text = read(environment()).toString();

            assertFalse(text.contains("test-only-token"), "en record skriver ut alla sina fält: " + text);
            assertTrue(text.contains("Huset"), "resten får synas: " + text);
        }
    }
}
