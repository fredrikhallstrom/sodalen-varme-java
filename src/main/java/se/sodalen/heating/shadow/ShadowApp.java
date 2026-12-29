package se.sodalen.heating.shadow;

// Hela skuggläget: källan, tjänsten och servern ihopkopplade, och programmets main.
public class ShadowApp implements AutoCloseable {

    // Bygger tjänsten och servern, och låter servern lyssna på tjänsten.
    public ShadowApp(ShadowDataSource dataSource, int port) {
    }

    // Startar servern och sedan tjänsten.
    public void start() {
    }

    // Den port servern faktiskt lyssnar på.
    public int port() {
        return 0;
    }

    // Stoppar tjänsten och servern.
    @Override
    public void close() {
    }

    // Läser inställningarna ur System.getenv() och startar. Fel i dem: en rad på System.err och slutkod 1.
    public static void main(String[] args) {
    }
}
