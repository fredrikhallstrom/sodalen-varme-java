package se.sodalen.heating.shadow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.sun.net.httpserver.HttpServer;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ShadowProgramTest {

    private static final ObjectMapper MAPPER = new ObjectMapper().registerModule(new JavaTimeModule());

    /** The first whole cycle of step 22, as if it had been read just now. */
    private static ObjectNode cycle() throws IOException {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                ShadowProgramTest.class.getResourceAsStream("/cycles.jsonl"), StandardCharsets.UTF_8))) {
            ObjectNode tree = (ObjectNode) MAPPER.readTree(reader.readLine());
            tree.remove("shows");
            tree.put("sampledAt", Instant.now().truncatedTo(ChronoUnit.SECONDS).toString());
            return tree;
        }
    }

    private static HttpResponse<String> get(String host, int port) throws IOException, InterruptedException {
        try (HttpClient http = HttpClient.newHttpClient()) {
            return http.send(HttpRequest.newBuilder(
                                    URI.create("http://" + host + ":" + port + "/api/v1/shadow"))
                            .timeout(Duration.ofSeconds(2)).build(),
                    HttpResponse.BodyHandlers.ofString());
        }
    }

    /** Asks until there is a snapshot: the first one is made on another thread. */
    private static JsonNode firstSnapshot(int port, Duration patience) throws Exception {
        Instant deadline = Instant.now().plus(patience);
        String last = "inget svar";
        while (Instant.now().isBefore(deadline)) {
            try {
                HttpResponse<String> response = get("127.0.0.1", port);
                if (response.statusCode() == 200) {
                    return MAPPER.readTree(response.body());
                }
                last = "status " + response.statusCode();
            } catch (IOException e) {
                last = e.toString();
            }
            Thread.sleep(50);
        }
        return fail("ingen snapshot över REST, senast: " + last);
    }

    /** main in a process of its own, with an environment of its own, against a Home Assistant made up here. */
    @Nested
    class TheProgram {

        @TempDir
        Path folder;

        private Process start(Map<String, String> settings) throws IOException {
            ProcessBuilder builder = new ProcessBuilder(
                    Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8",
                    "-cp", System.getProperty("java.class.path"), ShadowApplication.class.getName());
            for (String name : new String[] {"HA_URL", "HA_TOKEN", "HA_CIRCUIT", "SHADOW_PORT"}) {
                builder.environment().remove(name);
            }
            builder.environment().putAll(settings);
            return builder.redirectErrorStream(true).redirectOutput(folder.resolve("output.txt").toFile()).start();
        }

        private String output() throws IOException {
            return Files.readString(folder.resolve("output.txt"));
        }

        @Test
        void runsOnItsEnvironment() throws Exception {
            byte[] body = MAPPER.writeValueAsBytes(Map.of("service_response", cycle()));
            AtomicReference<String> authorization = new AtomicReference<>();
            AtomicReference<String> question = new AtomicReference<>();
            HttpServer homeAssistant = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            homeAssistant.createContext("/", exchange -> {
                authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
                question.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            homeAssistant.start();
            int port;
            try (ServerSocket free = new ServerSocket(0)) {
                port = free.getLocalPort();
            }
            Process program = start(Map.of(
                    "HA_URL", "http://127.0.0.1:" + homeAssistant.getAddress().getPort(),
                    "HA_TOKEN", "test-only-token",
                    "HA_CIRCUIT", "Huset",
                    "SHADOW_PORT", String.valueOf(port)));
            try {
                JsonNode snapshot;
                try {
                    snapshot = firstSnapshot(port, Duration.ofSeconds(15));
                } catch (AssertionError e) {
                    throw new AssertionError(e.getMessage() + "\nProgrammet skrev:\n" + output(), e);
                }

                assertEquals("fresh", snapshot.get("status").asText());
                assertTrue(snapshot.get("error").isNull());
                assertEquals("Bearer test-only-token", authorization.get());
                assertEquals("{\"name\":\"Huset\"}", question.get());
                assertTrue(program.isAlive(), "programmet ska fortsätta gå");
                assertFalse(output().contains("test-only-token"), "token ska aldrig skrivas ut");
                assertThrows(IOException.class, () -> get("127.0.0.2", port),
                        "bara 127.0.0.1: annars når hela nätet servern");
            } finally {
                program.destroyForcibly().waitFor();
                homeAssistant.stop(0);
            }
        }

        @Test
        void aMissingSettingIsSaidInWords() throws Exception {
            Process program = start(Map.of("HA_URL", "http://127.0.0.1:1", "HA_CIRCUIT", "Huset"));
            try {
                assertTrue(program.waitFor(15, TimeUnit.SECONDS), "programmet ska sluta, inte vänta");
                assertEquals(1, program.exitValue(), "slutkoden säger att det gick fel");
                assertTrue(output().contains("HA_TOKEN"), "säg vad som saknas: " + output());
            } finally {
                program.destroyForcibly().waitFor();
            }
        }
    }
}
