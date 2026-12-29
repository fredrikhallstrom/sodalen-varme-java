package se.sodalen.heating.shadow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class ShadowPropertiesTest {

    private static final URI HOME_ASSISTANT = URI.create("http://127.0.0.1:8123");

    private static void refused(String name, URI homeAssistant, String token, String circuit) {
        String message = assertThrows(IllegalArgumentException.class,
                () -> new ShadowProperties(homeAssistant, token, circuit)).getMessage();
        assertNotNull(message, "felet ska ha en text");
        assertTrue(message.contains(name), "felet ska säga att det gäller " + name + ": " + message);
    }

    @Nested
    class TheValues {

        @Test
        void areKept() {
            ShadowProperties properties = new ShadowProperties(HOME_ASSISTANT, "test-only-token", "Huset");

            assertEquals(HOME_ASSISTANT, properties.homeAssistant());
            assertEquals("test-only-token", properties.token());
            assertEquals("Huset", properties.circuit());
        }

        @Test
        void theTokenIsNotPrinted() {
            String text = new ShadowProperties(HOME_ASSISTANT, "test-only-token", "Huset").toString();

            assertFalse(text.contains("test-only-token"), "en record skriver ut alla sina fält: " + text);
            assertTrue(text.contains("Huset"), "resten får synas: " + text);
        }
    }

    @Nested
    class WhatIsMissing {

        @ParameterizedTest
        @NullSource
        @ValueSource(strings = {"", " "})
        void aTokenIsNeeded(String token) {
            refused("HA_TOKEN", HOME_ASSISTANT, token, "Huset");
        }

        @ParameterizedTest
        @NullSource
        @ValueSource(strings = {"", " "})
        void aCircuitIsNeeded(String circuit) {
            refused("HA_CIRCUIT", HOME_ASSISTANT, "test-only-token", circuit);
        }

        @Test
        void anAddressIsNeeded() {
            refused("HA_URL", null, "test-only-token", "Huset");
            refused("HA_URL", URI.create(""), "test-only-token", "Huset");
        }
    }
}
