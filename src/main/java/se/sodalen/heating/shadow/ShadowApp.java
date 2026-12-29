package se.sodalen.heating.shadow;


// Hela skuggläget: källan, tjänsten och servern ihopkopplade, och programmets main.
public class ShadowApp implements AutoCloseable {

    private final ShadowService service;
    private final ShadowServer server;

    // Bygger tjänsten och servern, och låter servern lyssna på tjänsten.
    public ShadowApp(ShadowDataSource dataSource, int port) {
        service = new ShadowService(dataSource);
        server = new ShadowServer(port);
        service.addListener(server::publish);
    }

    // Startar servern och sedan tjänsten.
    public void start() {
        server.start();
        service.start();
    }

    // Den port servern faktiskt lyssnar på.
    public int port() {
        return server.port();
    }

    // Stoppar tjänsten och servern.
    @Override
    public void close() {
        server.close();
        service.close();
    }

    // Läser inställningarna ur System.getenv() och startar. Fel i dem: en rad på System.err och slutkod 1.
    public static void main(String[] args) {
        try {
            ShadowSettings settings = ShadowSettings.fromEnvironment(System.getenv());
            HomeAssistantClient client = new HomeAssistantClient(settings.homeAssistant(), settings.token(), settings.circuit());
            ShadowApp app = new ShadowApp(client, settings.port());
            app.start();

        } catch (IllegalArgumentException e) {
            System.err.println(e.getMessage());
            System.exit(1);
        }
    }
}
