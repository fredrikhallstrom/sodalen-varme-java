package se.sodalen.heating.shadow;

import se.sodalen.heating.exception.IllegalPortFormatException;

import java.net.URI;
import java.util.HashMap;
import java.util.Map;

// Det programmet måste få veta utifrån. Läses ur miljövariabler, så att token aldrig hamnar i koden.
public record ShadowSettings(URI homeAssistant, String token, String circuit, int port) {

    public static final int DEFAULT_PORT = 8090;

    private static String required(Map<String, String> environment, String name) {
        String value = environment.get(name);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " saknas");
        }
        return value;
    }


    public static ShadowSettings fromEnvironment(Map<String, String> environment) {

        String url = required(environment, "HA_URL");
        String token = required(environment, "HA_TOKEN");
        String circuit = required(environment, "HA_CIRCUIT");

        URI homeAssistant = URI.create(url);

        String portText = environment.get("SHADOW_PORT");
        if (portText == null || portText.isBlank()) {
            portText = String.valueOf(DEFAULT_PORT);
        }

        int port;
        try {
            port = Integer.parseInt(portText);
            if (port < 0 || port > 65535) {
                throw new IllegalArgumentException("SHADOW_PORT måste vara mellan 1-65535");
            }
        } catch (NumberFormatException e) {
            throw new IllegalPortFormatException("SHADOW_PORT inte ett heltal: " + environment.get("SHADOW_PORT"));
        }
        return new ShadowSettings(homeAssistant, token, circuit, port);
    }                   // HA_URL, HA_TOKEN, HA_CIRCUIT och SHADOW_PORT; saknas eller är något fel: IllegalArgumentException med variabelns namn

    @Override
    public String toString() {
        return String.format("URL: %s - Circuit: %s - Port: %d", homeAssistant, circuit, port);
    }                   // allt utom token
}
