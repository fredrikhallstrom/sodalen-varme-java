package se.sodalen.heating.shadow;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class ShadowControllerTest {

    private final ShadowService service = new ShadowService(() -> {
        throw new IOException("ingen kontakt");
    });

    @Nested
    class TheAnswer {

        @Test
        void isNotReadyBeforeTheFirstCycle() throws Exception {
            MockMvcBuilders.standaloneSetup(new ShadowController(service)).build()
                    .perform(get("/api/v1/shadow"))
                    .andExpect(status().isServiceUnavailable());
        }

        @Test
        void isTheLatestSnapshot() throws Exception {
            service.pollOnce();

            MockMvcBuilders.standaloneSetup(new ShadowController(service)).build()
                    .perform(get("/api/v1/shadow"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("unavailable"))
                    .andExpect(jsonPath("$.error").value("ingen kontakt"));
        }
    }
}
