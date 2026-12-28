package se.sodalen.heating.shadow;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

public class HomeAssistantClient implements ShadowDataSource {
    private final URI baseUri;
    private final String token;
    private final String circuit;
    private final HttpClient http = HttpClient.newHttpClient();
    private final ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());

    // Konfigureras med HA-adress, bearer-token och värmekretsens namn.
    public HomeAssistantClient(URI baseUri, String token, String circuit) {
        this.baseUri = baseUri;
        this.token = token;
        this.circuit = circuit;
    }

    // Hämtar senaste cykeln via Home Assistants autentiserade services-API.
    @Override
    public ShadowCycle fetch() throws IOException {
        URI uri = baseUri.resolve("/api/services/sodalen_heating/get_shadow_cycle?return_response");
        String body = mapper.writeValueAsString(Map.of("name", circuit));

        HttpRequest request = HttpRequest.newBuilder(uri)
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .timeout(Duration.ofSeconds(4))
                .build();

        try {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new IOException("Home Assistant svarade " + response.statusCode());
            }
            JsonNode tree = mapper.readTree(response.body());
            return mapper.treeToValue(tree.get("service_response"), ShadowCycle.class);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Anropet avbröts", e);
        }
    }

}
