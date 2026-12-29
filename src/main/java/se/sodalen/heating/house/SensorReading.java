package se.sodalen.heating.house;

import se.sodalen.heating.helper.Parsing;

import javax.swing.*;
import java.net.PasswordAuthentication;
import java.util.Map;
// En inomhusgivare som regleringen ser den. temperature null = svarar inte. offset är den fasta
// kalibreringen (det enda självinlärningen inte kan hitta själv), stratification dras av per K av
// (tillopp - rumsmål). maxAge null = kretsens sensor_max_age_seconds gäller. active false = läses och
// visas men vägs inte in. featured = visas på egen rad.
public record SensorReading(String key, Double temperature, String role, double weight, double offset,
                            double stratification, Double maxAge, boolean active, boolean featured) {

    // Pythons standardvärden, som tre kortare konstruktorer du skriver själv:
    //   SensorReading(String key, Double temperature)                        // role ROLE_ROOM, weight 1.0, offset 0.0,
    //                                                                        // stratification 0.0, maxAge null, active true, featured false
    //   SensorReading(String key, Double temperature, String role, double weight)   // resten standard
    //   SensorReading(String key, Double temperature, String role, double weight, double offset, double stratification)

    public SensorReading(String key, Double temperature) {
        this(key, temperature, Model.ROLE_ROOM, 1.0, 0.0, 0.0, null, true, false);
    }

    SensorReading(String key, Double temperature, String role, double weight) {
        this(key, temperature, role, weight, 0.0, 0.0, null, true, false);
    }

    SensorReading(String key, Double temperature, String role, double weight, double offset, double stratification) {
        this(key, temperature, role, weight, offset, stratification, null, true, false);
    }

    public boolean available() {
        // temperaturen finns (inte null)
        return temperature != null;
    }

    public static SensorReading fromDict(Map<String, ?> data) {
        String key = (String) data.get("key");
        Double temperature = Parsing.asOptionalFloat(data.get("temperature"));
        String role = Model.ROLE_ROOM;
        if (data.get("role") instanceof String string) {
            if (!string.isBlank()) {
                role = string;
            }
        }
        double weight = Parsing.asFloat(data.get("weight"), 1.0);
        double offset = Parsing.asFloat(data.get("offset"), 0.0);
        double stratification = Parsing.asFloat(data.get("stratification"), 0.0);
        Double maxAge = Parsing.asOptionalFloat(data.get("max_age"));
        boolean active = !Boolean.FALSE.equals(data.get("active"));
        boolean featured = Boolean.TRUE.equals(data.get("featured"));


        return new SensorReading(
                key,
                temperature,
                role,
                weight,
                offset,
                stratification,
                maxAge,
                active,
                featured
        );
    }                   // key, temperature, role, weight, offset, stratification, max_age, active, featured; det som saknas har standardvärdet
}
