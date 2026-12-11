package se.sodalen.heating.shadow;

import java.io.IOException;

@FunctionalInterface
public interface ShadowDataSource {

    // Läser en fullständig, versionsmärkt HA-cykel.
    ShadowCycle fetch() throws IOException;
}
