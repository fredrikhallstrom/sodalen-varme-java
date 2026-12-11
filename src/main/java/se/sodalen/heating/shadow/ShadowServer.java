package se.sodalen.heating.shadow;

public class ShadowServer implements AutoCloseable {

    public static final String REST_PATH = "/api/v1/shadow";
    public static final String WEBSOCKET_PATH = "/api/v1/shadow/live";

    // Port 0 låter operativsystemet välja en ledig port, främst för tester.
    public ShadowServer(int port) {
    }

    // Sparar senaste snapshoten och sänder den till anslutna WebSocket-klienter.
    public void publish(ShadowSnapshot snapshot) {
    }

    // Startar HTTP- och WebSocket-endpoints på loopback.
    public void start() {
    }

    // Den port servern faktiskt lyssnar på.
    public int port() {
        return 0;
    }

    // Stoppar servern och stänger WebSocket-anslutningar.
    @Override
    public void close() {
    }
}
