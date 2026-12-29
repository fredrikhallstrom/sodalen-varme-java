package se.sodalen.heating.shadow;

import org.springframework.http.ResponseEntity;

/** REST: den senaste snapshoten, eller 503 före den första. */
public class ShadowController {
    public static final String PATH = "/api/v1/shadow";

    public ShadowController(ShadowService service) {
    }

    public ResponseEntity<ShadowSnapshot> latest() {
        return null;
    }
}
