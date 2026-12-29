package se.sodalen.heating.shadow;

import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

/** Säger vilken adress ShadowLiveFeed svarar på. */
public class ShadowWebSocket implements WebSocketConfigurer {

    public ShadowWebSocket(ShadowLiveFeed feed) {
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
    }
}
