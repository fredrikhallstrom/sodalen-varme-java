package se.sodalen.heating.house;

import kotlin.Function;
import se.sodalen.heating.helper.Parsing;

import java.net.PasswordAuthentication;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

// En cykels mätningar. Publika fält i Pythons ordning med Pythons standardvärden; bara dt måste
// anges. Home Assistant-sidan fyller i en sådan här, tar en ControlOutput ut och sparar LearnedState.
public class ControlInputs {

    public double dt;
    public Double flow = null;
    public Double ret = null;
    public Double outdoor = null;
    public List<SensorReading> indoor = new ArrayList<>();
    public boolean overrideActive = false;
    public Double position = null;              // ventilläget Shellyn rapporterar, om den vet ett
    public boolean targetChanged = false;
    public boolean heatingEnabled = true;
    public boolean hotWater = false;            // pannan gör hushållets varmvatten: går före varje skäl att stanna
    public Double wind = null;
    public Double windBearing = null;
    public Double sunElevation = null;
    public Double cloud = null;
    public Double sunlight = null;              // solen på väggarna nu, kW/m2; null utan väggar i konfigurationen
    public Double hour = null;                  // lokal timme 0-24: hushållet är en värmekälla med dygnsrytm
    public List<Forecast> forecast = new ArrayList<>();
    public Double boiler = null;                // pannans egen temperatur, för ventilkartan
    public boolean boilerFailing = false;       // pannvakten säger att pannan sviktar: ventilens förstärkning lärs inte
    public Double boilerLimit = null;           // brännarens larmgräns (alarm_below); null utan brännare, då gör pannskyddet inget
    public boolean sweeping = false;            // brännaren hålls av för sotaren: går före varmvattnet också
    public String emergency = Model.EMERGENCY_OFF;
    public Double sinceFailsafe = null;         // sekunder sedan Shellyns vakthund senast lämnade tillbaka ventilen

    public ControlInputs(double dt) {
        this.dt = dt;
    }                   // Pythons enda fält utan standardvärde

    private static Double parser(Map<String, ?> data, String string) {
        return Parsing.asOptionalFloat(data.get(string));
    }

    public static ControlInputs fromDict(Map<String, ?> data) {
        ControlInputs inputs = new ControlInputs(Parsing.asFloat(data.get("dt"), 0.0));
        inputs.flow = parser(data, "flow");
        inputs.ret = parser(data, "ret");
        inputs.outdoor = parser(data, "outdoor");
        inputs.position = parser(data, "position");
        inputs.hour = parser(data, "hour");
        inputs.wind = parser(data, "wind");
        inputs.windBearing = parser(data, "wind_bearing");
        inputs.sunElevation = parser(data, "sun_elevation");
        inputs.cloud = parser(data, "cloud");
        inputs.sunlight = parser(data, "sunlight");
        inputs.boiler = parser(data, "boiler");
        inputs.boilerLimit = parser(data, "boiler_limit");
        inputs.sinceFailsafe = parser(data, "since_failsafe");
        inputs.overrideActive = Boolean.TRUE.equals(data.get("override_active"));
        inputs.targetChanged = Boolean.TRUE.equals(data.get("target_changed"));
        inputs.heatingEnabled = !Boolean.FALSE.equals(data.get("heating_enabled"));
        inputs.hotWater = Boolean.TRUE.equals(data.get("hot_water"));
        inputs.boilerFailing = Boolean.TRUE.equals(data.get("boiler_failing"));
        inputs.sweeping = Boolean.TRUE.equals(data.get("sweeping"));

        if (data.get("emergency") instanceof String emergency) {
            if (!emergency.isBlank()) {
                inputs.emergency = emergency;
            }
        }

        if (data.get("indoor") instanceof List<?> sensors) {
            for (Object item : sensors) {
                inputs.indoor.add(SensorReading.fromDict(Parsing.asMapping(item)));
            }
        }

        if (data.get("forecast") instanceof List<?> forecasts) {
            for (Object item : forecasts) {
                if (item instanceof List<?> pair && pair.size() == 2) {
                    double hour = Parsing.asFloat(pair.get(0), 0.0);
                    Map<String, ?> weather = Parsing.asMapping(pair.get(1));
                    Conditions conditions = new Conditions(
                            Parsing.asFloat(weather.get("outdoor"), 0.0),
                            parser(weather, "wind"),
                            parser(weather, "bearing"),
                            Parsing.asFloat(weather.get("sun"), 0.0),
                            parser(weather, "hour")
                    );
                    inputs.forecast.add(new Forecast(hour, conditions));
                }
            }
        }
        return inputs;
    }                   // alla fält ur Pythons karta; det som saknas har standardvärdet
}
