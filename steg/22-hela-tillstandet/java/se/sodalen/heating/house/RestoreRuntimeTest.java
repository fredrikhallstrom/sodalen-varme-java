package se.sodalen.heating.house;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

class RestoreRuntimeTest {

    @Nested
    class TheRuntime {

        @Test
        void readsTheWarningAndTheLead() {
            HeatingController controller = new HeatingController(new Tuning());

            controller.restoreRuntime(Map.of("starved", true, "burner_lead", 300));

            assertTrue(controller.starved);
            assertEquals(300.0, controller.burnerLeadSeconds());
        }

        @Test
        void whatIsMissingChangesNothing() {
            HeatingController controller = new HeatingController(new Tuning());

            controller.restoreRuntime(Map.of());

            assertFalse(controller.starved);
            assertEquals(1800.0, controller.burnerLeadSeconds());
        }
    }
}
