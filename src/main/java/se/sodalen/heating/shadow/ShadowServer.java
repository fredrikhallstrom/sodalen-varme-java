package se.sodalen.heating.shadow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import io.javalin.Javalin;
import io.javalin.json.JavalinJackson;
import io.javalin.websocket.WsContext;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public class ShadowServer implements AutoCloseable {

    public static final String REST_PATH = "/api/v1/shadow";
    public static final String WEBSOCKET_PATH = "/api/v1/shadow/live";

    private final int port;
    private final Javalin app;
    private volatile ShadowSnapshot latest;
    private final Set<WsContext> clients = ConcurrentHashMap.newKeySet();

    // Port 0 låter operativsystemet välja en ledig port, främst för tester.
    public ShadowServer(int port) {
        this.port = port;
        ObjectMapper mapper = new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        this.app = Javalin.create(javalinConfig -> {
            javalinConfig.jsonMapper(new JavalinJackson(mapper, false));
            javalinConfig.routes.get(REST_PATH, ctx -> {
                if (latest == null) {
                    ctx.status(503);
                } else {
                    ctx.json(latest);
                }
            });

            javalinConfig.routes.ws(WEBSOCKET_PATH, wsConfig -> {
                wsConfig.onConnect(ctx -> {
                    clients.add(ctx);
                    if (latest != null) {
                        ctx.send(latest);
                    }
                });
                wsConfig.onClose(clients::remove);
            });
        });
    }

    // Sparar senaste snapshoten och sänder den till anslutna WebSocket-klienter.
    public void publish(ShadowSnapshot snapshot) {
        latest = snapshot;
        for (WsContext ctx : clients) {
            if (ctx.session.isOpen()) {
                try {
                    ctx.send(snapshot);
                } catch (RuntimeException e) {
                    clients.remove(ctx);
                }
            }
        }
    }

    // Startar HTTP- och WebSocket-endpoints på loopback.
    public void start() {
        app.start("127.0.0.1", port);
    }

    // Den port servern faktiskt lyssnar på.
    public int port() {
        return app.port();
    }

    // Stoppar servern och stänger WebSocket-anslutningar.
    @Override
    public void close() {
        app.stop();
    }
}
