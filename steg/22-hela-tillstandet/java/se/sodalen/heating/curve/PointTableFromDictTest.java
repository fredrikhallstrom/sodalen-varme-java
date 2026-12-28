package se.sodalen.heating.curve;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

class PointTableFromDictTest {

    private static final Map<String, Object> CELL = Map.of(
            "w", 6.5, "m", 24.25, "q", 3.5, "o", -7.125, "v", 4.5, "a", 1.75);

    @Nested
    class TheCell {

        @Test
        void readsEveryNumber() {
            Cell cell = Cell.fromDict(CELL);

            assertNotNull(cell, "Cell.fromDict svarade null");
            assertEquals(6.5, cell.weight());
            assertEquals(24.25, cell.mean());
            assertEquals(3.5, cell.m2());
            assertEquals(-7.125, cell.outdoor());
            assertEquals(4.5, cell.wind());
            assertEquals(1.75, cell.age());
        }

        @Test
        void whatIsMissingIsZero() {
            Cell cell = Cell.fromDict(Map.of("w", 2));

            assertNotNull(cell, "Cell.fromDict svarade null");
            assertEquals(2.0, cell.weight(), "ett heltal ur JSON går också bra");
            assertEquals(0.0, cell.mean());
            assertEquals(0.0, cell.age());
        }

        @Test
        void onlyTheNeedAndTheOutdoorsMayBeNegative() {
            Cell cell = Cell.fromDict(Map.of("w", -1.0, "m", -2.0, "q", -3.0, "o", -4.0, "v", -5.0, "a", -6.0));

            assertNotNull(cell, "Cell.fromDict svarade null");
            assertEquals(0.0, cell.weight());
            assertEquals(-2.0, cell.mean());
            assertEquals(0.0, cell.m2());
            assertEquals(-4.0, cell.outdoor());
            assertEquals(0.0, cell.wind());
            assertEquals(0.0, cell.age());
        }
    }

    @Nested
    class TheTable {

        @Test
        void findsTheCellByItsKey() {
            PointTable table = PointTable.fromDict(Map.of("-4:2", CELL, "3:0", Map.of("w", 1.25)));

            assertNotNull(table, "PointTable.fromDict svarade null");
            assertEquals(6.5, table.hoursAt(-7.0, 13.0), "fack -4 är -8 till -6 grader, del 2 är 12 till 18");
            assertEquals(1.25, table.hoursAt(6.5, 1.0));
            assertEquals(0.0, table.hoursAt(-7.0, 1.0), "samma fack, en annan del av dygnet");
        }

        @Test
        void nothingStoredIsAnEmptyTable() {
            assertNotNull(PointTable.fromDict(Map.of()), "PointTable.fromDict svarade null");
            assertTrue(PointTable.fromDict(Map.of()).bins().isEmpty());
        }

        @Test
        void theRestoredTableGoesOnLearning() {
            PointTable table = PointTable.fromDict(Map.of("-4:2", CELL));

            assertNotNull(table, "PointTable.fromDict svarade null");
            table.add(-7.0, 24.0, 3.0, 13.0, 0.5);
            assertEquals(7.0, table.hoursAt(-7.0, 13.0));
        }
    }
}
