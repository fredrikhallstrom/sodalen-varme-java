package se.sodalen.heating.shadow;

import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import tools.jackson.databind.json.JsonMapper;

/** WebSocket: den senaste snapshoten vid anslutning, sedan varje ny. */
public class ShadowLiveFeed extends TextWebSocketHandler {
    public static final String PATH = "/api/v1/shadow/live";

    public ShadowLiveFeed(ShadowService service, JsonMapper mapper) {
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
    }

    public void publish(ShadowSnapshot snapshot) {
    }
}
