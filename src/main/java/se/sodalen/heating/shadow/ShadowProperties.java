package se.sodalen.heating.shadow;

import java.net.URI;

/** Inställningarna, ifyllda av Spring ur application.properties. */
public record ShadowProperties(URI homeAssistant, String token, String circuit) {

    /** Allt utom token. */
    @Override
    public String toString() {
        return null;
    }
}
