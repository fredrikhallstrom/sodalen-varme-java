package se.sodalen.heating.shadow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/** The whole application, started by Spring, with a data source made up here in Home Assistant's place. */
@SpringBootTest(
        classes = {ShadowApplication.class, ShadowApplicationTest.MadeUpHome.class},
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"HA_URL=http://127.0.0.1:1", "HA_TOKEN=test-only-token", "HA_CIRCUIT=Huset"})
class ShadowApplicationTest {

    private static final ObjectMapper MAPPER = new ObjectMapper().registerModule(new JavaTimeModule());

    /** Not annotated, so that only this test finds it: the program itself scans this package too. */
    static class MadeUpHome {
        static final AtomicLong CYCLE_ID = new AtomicLong(1);
        static final AtomicInteger ASKED = new AtomicInteger();

        @Bean
        @Primary
        ShadowDataSource madeUpSource() throws IOException {
            ObjectNode tree;
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                    ShadowApplicationTest.class.getResourceAsStream("/cycles.jsonl"), StandardCharsets.UTF_8))) {
                tree = (ObjectNode) MAPPER.readTree(reader.readLine());
            }
            tree.remove("shows");
            tree.put("sampledAt", Instant.now().truncatedTo(ChronoUnit.SECONDS).toString());
            return () -> {
                ASKED.incrementAndGet();
                return MAPPER.treeToValue(tree.deepCopy().put("cycleId", CYCLE_ID.get()), ShadowCycle.class);
            };
        }
    }

    @LocalServerPort
    int port;

    @Autowired
    ShadowService service;

    private HttpResponse<String> get() throws Exception {
        try (HttpClient http = HttpClient.newHttpClient()) {
            return http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/shadow"))
                    .timeout(Duration.ofSeconds(3)).build(), HttpResponse.BodyHandlers.ofString());
        }
    }

    private Client connect() throws Exception {
        Client client = new Client();
        client.socket = HttpClient.newHttpClient().newWebSocketBuilder()
                .buildAsync(URI.create("ws://127.0.0.1:" + port + "/api/v1/shadow/live"), client)
                .get(5, TimeUnit.SECONDS);
        return client;
    }

    @Nested
    class TheRest {

        @Test
        void answersTheSameJsonAsBefore() throws Exception {
            service.pollOnce();

            HttpResponse<String> response = get();
            JsonNode snapshot = MAPPER.readTree(response.body());

            assertEquals(200, response.statusCode());
            assertEquals(1, snapshot.get("schemaVersion").asInt());
            assertEquals("fresh", snapshot.get("status").asText());
            assertFalse(snapshot.get("java").isNull(), "regulatorn ska ha räknat");
            assertTrue(snapshot.get("sampledAt").isTextual(), "tiden som text, inte som ett tal: " + response.body());
            assertTrue(snapshot.has("error") && snapshot.get("error").isNull(), "det som saknas är null, inte borta");
        }
    }

    @Nested
    class TheLiveFeed {

        @Test
        void beginsWithTheLatestSnapshot() throws Exception {
            service.pollOnce();
            Client client = connect();

            assertEquals(MAPPER.readTree(get().body()), client.next(), "samma JSON på båda");
            client.socket.abort();
        }

        @Test
        void sendsEveryNewSnapshotToThoseStillThere() throws Exception {
            service.pollOnce();
            Client first = connect();
            Client gone = connect();
            Client last = connect();
            first.next();
            gone.next();
            last.next();
            gone.socket.sendClose(WebSocket.NORMAL_CLOSURE, "klar").get(5, TimeUnit.SECONDS);

            long cycleId = MadeUpHome.CYCLE_ID.incrementAndGet();
            service.pollOnce();

            for (Client there : new Client[] {first, last}) {
                JsonNode message = there.next();
                while (message.get("cycleId").asLong() != cycleId) {
                    message = there.next();
                }
                there.socket.abort();
            }
        }
    }

    @Nested
    class ThePolling {

        @Test
        void asksAgainEveryFiveSeconds() throws Exception {
            int before = MadeUpHome.ASKED.get();
            Thread.sleep(11_000);
            int asked = MadeUpHome.ASKED.get() - before;

            assertTrue(asked == 2 || asked == 3, "två eller tre gånger på elva sekunder, inte " + asked);
        }
    }

    private static final class Client implements WebSocket.Listener {
        private final StringBuilder current = new StringBuilder();
        private final BlockingQueue<String> messages = new LinkedBlockingQueue<>();
        private WebSocket socket;

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            current.append(data);
            if (last) {
                messages.add(current.toString());
                current.setLength(0);
            }
            webSocket.request(1);
            return null;
        }

        JsonNode next() throws Exception {
            String message = messages.poll(4, TimeUnit.SECONDS);
            assertNotNull(message, "inget kom på WebSocket");
            return MAPPER.readTree(message);
        }
    }
}
