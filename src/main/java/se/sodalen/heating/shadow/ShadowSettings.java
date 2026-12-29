package se.sodalen.heating.shadow;

import java.net.URI;
import java.util.Map;

// Det programmet måste få veta utifrån. Läses ur miljövariabler, så att token aldrig hamnar i koden.
public record ShadowSettings(URI homeAssistant, String token, String circuit, int port) {

    public static final int DEFAULT_PORT = 8090;

    public static ShadowSettings fromEnvironment(Map<String, String> environment) {
        return null;
    }                   // HA_URL, HA_TOKEN, HA_CIRCUIT och SHADOW_PORT; saknas eller är något fel: IllegalArgumentException med variabelns namn

    @Override
    public String toString() {
        return null;
    }                   // allt utom token
}
