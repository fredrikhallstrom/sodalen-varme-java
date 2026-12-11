package se.sodalen.heating.shadow;

import java.io.IOException;
import java.net.URI;

public class HomeAssistantClient implements ShadowDataSource {

    // Konfigureras med HA-adress, bearer-token och värmekretsens namn.
    public HomeAssistantClient(URI baseUri, String token, String circuit) {
    }

    // Hämtar senaste cykeln via Home Assistants autentiserade services-API.
    @Override
    public ShadowCycle fetch() throws IOException {
        return null;
    }
}
