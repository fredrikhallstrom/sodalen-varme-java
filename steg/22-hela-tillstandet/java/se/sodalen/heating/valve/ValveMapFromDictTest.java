package se.sodalen.heating.valve;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

class ValveMapFromDictTest {

    private static Map<String, Object> stored() {
        List<Double> share = new ArrayList<>(Collections.nCopies(ValveMap.BANDS, null));
        List<Double> weight = new ArrayList<>(Collections.nCopies(ValveMap.BANDS, 0.0));
        share.set(4, 0.2);
        weight.set(4, 3600.0);
        share.set(8, 0.6);
        weight.set(8, 7200.0);
        Map<String, Object> data = new HashMap<>();
        data.put("share", share);
        data.put("weight", weight);
        data.put("shadow_error", 2.5);
        data.put("shadow_seconds", 900.0);
        return data;
    }

    @Nested
    class TheMap {

        @Test
        void readsTheBands() {
            ValveMap map = ValveMap.fromDict(stored());

            assertNotNull(map, "ValveMap.fromDict svarade null");
            assertEquals(0.2, map.share(4));
            assertEquals(3600.0, map.weight(4));
            assertEquals(0.6, map.share(8));
            assertEquals(7200.0, map.weight(8));
            assertNull(map.share(5), "ett band utan data är null, inte 0");
            assertEquals(0.0, map.weight(5));
        }

        @Test
        void readsTheScore() {
            ValveMap map = ValveMap.fromDict(stored());

            assertNotNull(map, "ValveMap.fromDict svarade null");
            assertEquals(2.5, map.shadowError());
            assertEquals(900.0, map.shadowSeconds());
        }

        @Test
        void anUnscoredMapHasNoError() {
            Map<String, Object> data = stored();
            data.put("shadow_error", null);
            ValveMap map = ValveMap.fromDict(data);

            assertNotNull(map, "ValveMap.fromDict svarade null");
            assertNull(map.shadowError());
        }

        @Test
        void theRestoredMapAnswers() {
            ValveMap map = ValveMap.fromDict(stored());

            assertNotNull(map, "ValveMap.fromDict svarade null");
            assertEquals(30.0, map.positionFor(50.0, 30.0, 80.0), 1e-9, "40 % pannvatten: mitt mellan 20 och 40 % öppet");
        }
    }

    @Nested
    class WhatIsMissing {

        @Test
        void nothingStoredIsANewMap() {
            ValveMap map = ValveMap.fromDict(Map.of());

            assertNotNull(map, "ValveMap.fromDict svarade null");
            assertNull(map.share(4));
            assertEquals(0.0, map.weight(4));
            assertNull(map.shadowError());
            assertEquals(0.0, map.shadowSeconds());
        }

        @Test
        void aListOfAnotherLengthIsLeftOut() {
            Map<String, Object> data = stored();
            data.put("share", List.of(0.1, 0.2));
            ValveMap map = ValveMap.fromDict(data);

            assertNotNull(map, "ValveMap.fromDict svarade null");
            assertNull(map.share(0));
            assertEquals(3600.0, map.weight(4), "den andra listan räknas ändå");
        }
    }
}
