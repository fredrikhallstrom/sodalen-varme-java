package se.sodalen.heating.shadow;

import java.time.Clock;
import java.util.function.Consumer;

public class ShadowService implements AutoCloseable {

    public static final int SCHEMA_VERSION = 1;
    public static final int POLL_INTERVAL_SECONDS = 5;
    public static final int STALE_AFTER_SECONDS = 90;

    // Äger polling och jämför bara en ny cykel från källan. Går på datorns klocka.
    public ShadowService(ShadowDataSource dataSource) {
        this(dataSource, Clock.systemUTC());
    }

    // Klockan säger hur gammal en cykel är; testerna ställer den själva.
    public ShadowService(ShadowDataSource dataSource, Clock clock) {
    }

    // Hämtar och jämför en cykel; fel från källan ska inte döljas.
    public ShadowSnapshot pollOnce() {
        return null;
    }

    // Senaste resultatet, eller null innan första kompletta cykeln.
    public ShadowSnapshot latest() {
        return null;
    }

    // Lyssnaren får samma snapshot som REST och WebSocket visar.
    public void addListener(Consumer<ShadowSnapshot> listener) {
    }

    // Startar polling med intervallet POLL_INTERVAL_SECONDS.
    public void start() {
    }

    // Stoppar polling och frigör resurser.
    @Override
    public void close() {
    }
}
