package se.sodalen.heating.shadow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

class ShadowServerTest {

    private static ShadowSnapshot snapshot(long cycleId) {
        ShadowValues values = new ShadowValues(
                "heating", "värme", 21.0, -5.0, 45.0, 38.0, 44.0, 18.0, 44.0,
                0.0, 0.0, 0.0, 7.0, 10.0, 1.0, 0.9, 3.5, true, List.of(), List.of());
        return new ShadowSnapshot(
                1, "test-instance", cycleId, Instant.parse("2026-12-11T20:30:00Z"),
                "fresh", values, values, Map.of("flowSetpoint", 0.0), null);
    }

    @Nested
    class TheRest {

        @Test
        void servesLatestSnapshotOverRest() throws Exception {
            try (ShadowServer server = new ShadowServer(0)) {
                server.publish(snapshot(7));
                server.start();

                var response = HttpClient.newHttpClient().send(
                        java.net.http.HttpRequest.newBuilder(
                                URI.create("http://127.0.0.1:" + server.port() + ShadowServer.REST_PATH))
                                .GET().build(),
                        java.net.http.HttpResponse.BodyHandlers.ofString());

                assertEquals(200, response.statusCode());
                assertTrue(response.body().contains("\"cycleId\":7"));
                assertTrue(response.body().contains("\"schemaVersion\":1"));
                assertTrue(response.body().contains("\"sampledAt\":\"2026-12-11T20:30:00Z\""),
                        "tiden som text, inte som ett tal: " + response.body());
                assertTrue(response.body().contains("\"error\":null"), "det som saknas är null, inte borta");
            }
        }
    }

    @Nested
    class TheLiveFeed {

        @Test
        void publishesRestSnapshotToWebSocket() throws Exception {
            try (ShadowServer server = new ShadowServer(0)) {
                server.publish(snapshot(7));
                server.start();
                SnapshotListener listener = new SnapshotListener();
                WebSocket socket = HttpClient.newHttpClient().newWebSocketBuilder()
                        .buildAsync(
                                URI.create("ws://127.0.0.1:" + server.port() + ShadowServer.WEBSOCKET_PATH),
                                listener)
                        .get(5, TimeUnit.SECONDS);

                String initial = listener.nextMessage();
                var response = HttpClient.newHttpClient().send(
                        java.net.http.HttpRequest.newBuilder(
                                URI.create("http://127.0.0.1:" + server.port() + ShadowServer.REST_PATH))
                                .GET().build(),
                        java.net.http.HttpResponse.BodyHandlers.ofString());
                assertEquals(response.body(), initial);

                server.publish(snapshot(8));
                String updated = listener.nextMessage();
                assertTrue(updated.contains("\"cycleId\":8"));
                socket.sendClose(WebSocket.NORMAL_CLOSURE, "done").get(5, TimeUnit.SECONDS);
            }
        }
    }

    private static final class SnapshotListener implements WebSocket.Listener {
        private final StringBuilder current = new StringBuilder();
        private final BlockingQueue<String> messages = new LinkedBlockingQueue<>();

        @Override
        public void onOpen(WebSocket webSocket) {
            webSocket.request(1);
        }

        @Override
        public java.util.concurrent.CompletionStage<?> onText(
                WebSocket webSocket, CharSequence data, boolean last) {
            current.append(data);
            if (last) {
                messages.add(current.toString());
                current.setLength(0);
            }
            webSocket.request(1);
            return null;
        }

        String nextMessage() throws InterruptedException {
            return messages.poll(5, TimeUnit.SECONDS);
        }
    }
}
