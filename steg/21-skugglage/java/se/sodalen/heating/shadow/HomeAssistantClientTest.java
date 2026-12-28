package se.sodalen.heating.shadow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

class HomeAssistantClientTest {

    @Nested
    class TheFetch {

        @Test
        void fetchesAnAuthenticatedSnapshot() throws Exception {
            AtomicReference<String> method = new AtomicReference<>();
            AtomicReference<String> authorization = new AtomicReference<>();
            AtomicReference<String> query = new AtomicReference<>();
            AtomicReference<String> requestBody = new AtomicReference<>();
            String responseBody = """
                    {"service_response":{
                      "schemaVersion":1,
                      "sourceInstanceId":"python-test",
                      "cycleId":42,
                      "sampledAt":"2026-12-11T20:30:00Z",
                      "tuning":{},
                      "inputs":{},
                      "stateBefore":{},
                      "pythonOutput":{}
                    }}
                    """;
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/api/services/sodalen_heating/get_shadow_cycle", exchange -> {
                method.set(exchange.getRequestMethod());
                authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
                query.set(exchange.getRequestURI().getQuery());
                requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                byte[] body = responseBody.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            server.start();

            try {
                URI baseUri = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
                ShadowCycle cycle = new HomeAssistantClient(baseUri, "test-only-token", "Huset").fetch();

                assertEquals("POST", method.get());
                assertEquals("Bearer test-only-token", authorization.get());
                assertEquals("return_response", query.get());
                assertEquals("{\"name\":\"Huset\"}", requestBody.get());
                assertEquals(42, cycle.cycleId());
                assertEquals("python-test", cycle.sourceInstanceId());
                assertEquals(Instant.parse("2026-12-11T20:30:00Z"), cycle.sampledAt());
            } finally {
                server.stop(0);
            }
        }

        @Test
        void aRefusalIsAnError() throws Exception {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                byte[] body = "{\"message\":\"nej\"}".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(401, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            server.start();

            try {
                URI baseUri = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
                HomeAssistantClient client = new HomeAssistantClient(baseUri, "wrong-token", "Huset");

                assertThrows(IOException.class, client::fetch);
            } finally {
                server.stop(0);
            }
        }
    }
}
