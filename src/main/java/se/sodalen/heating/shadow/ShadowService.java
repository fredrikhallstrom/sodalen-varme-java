package se.sodalen.heating.shadow;

import se.sodalen.heating.helper.Parsing;
import se.sodalen.heating.house.*;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

public class ShadowService implements AutoCloseable {

    public static final int SCHEMA_VERSION = 1;
    public static final int POLL_INTERVAL_SECONDS = 5;
    public static final int STALE_AFTER_SECONDS = 90;

    private final ShadowDataSource dataSource;
    private final Clock clock;
    private volatile ShadowSnapshot latest;
    private final List<Consumer<ShadowSnapshot>> listeners = new CopyOnWriteArrayList<>();
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();

    // Äger polling och jämför bara en ny cykel från källan. Går på datorns klocka.
    public ShadowService(ShadowDataSource dataSource) {
        this(dataSource, Clock.systemUTC());
    }

    // Klockan säger hur gammal en cykel är; testerna ställer den själva.
    public ShadowService(ShadowDataSource dataSource, Clock clock) {
        this.dataSource = dataSource;
        this.clock = clock;
    }

    // Hämtar och jämför en cykel; fel från källan ska inte döljas.
    public ShadowSnapshot pollOnce() {
        try {
            ShadowCycle cycle = dataSource.fetch();
            if (cycle.schemaVersion() != SCHEMA_VERSION) {
                latest = withoutValues(cycle, "error", "Okänd schemaVersion: " + cycle.schemaVersion());
            } else if (isSameCycle(cycle)) {
                latest = withStatus(latest, freshness(cycle.sampledAt()), null);
            } else {
                try {
                    latest = compare(cycle);
                } catch (RuntimeException e) {
                    latest = withoutValues(cycle, "error", e.toString());
                }
            }

        } catch (IOException | RuntimeException e) {
            if (latest == null) {
                latest = withoutValues(null, "unavailable", e.getMessage());
            } else {
                latest = withStatus(latest, "unavailable", e.getMessage());
            }
        }

        for (Consumer<ShadowSnapshot> listener : listeners) {
            listener.accept(latest);
        }

        return latest;
    }

    private ShadowSnapshot withoutValues(ShadowCycle cycle, String status, String error) {
        if (cycle == null) {
            return new ShadowSnapshot(SCHEMA_VERSION, null, 0, null, status, null, null, Map.of(), error);
        }
        return new ShadowSnapshot(cycle.schemaVersion(), cycle.sourceInstanceId(), cycle.cycleId(),
                cycle.sampledAt(), status, null, null, Map.of(), error);
    }

    private boolean isSameCycle(ShadowCycle cycle) {
        return latest != null
                && latest.java() != null
                && cycle.cycleId() == latest().cycleId()
                && cycle.sourceInstanceId().equals(latest.sourceInstanceId());
    }

    private ShadowSnapshot withStatus(ShadowSnapshot snapshot, String status, String error) {
        return new ShadowSnapshot(snapshot.schemaVersion(), snapshot.sourceInstanceId(), snapshot.cycleId(),
                snapshot.sampledAt(), status, snapshot.reference(), snapshot.java(), snapshot.differences(), error);
    }

    private ShadowSnapshot compare(ShadowCycle cycle) {
        Tuning tuning = Model.tuningFromDict(cycle.tuning());
        LearnedState state = LearnedState.fromDict(Parsing.asMapping(cycle.stateBefore().get("learned")), tuning);

        HeatingController controller = new HeatingController(tuning, state, null, null, null, null);
        ControlInputs inputs = controlInputs(cycle.inputs());

        ControlOutput output = controller.step(inputs);
        ShadowValues javaValues = javaValues(inputs, output);
        ShadowValues pythonValues = pythonValues(inputs, cycle.pythonOutput());
        return new ShadowSnapshot(cycle.schemaVersion(), cycle.sourceInstanceId(), cycle.cycleId(),
                cycle.sampledAt(), freshness(cycle.sampledAt()), pythonValues, javaValues, differences(javaValues, pythonValues), null);
    }

    private static Map<String, Double> differences(ShadowValues java, ShadowValues python) {
        Map<String, Double> map = new HashMap<>();
        addDifference(map, "indoor", java.indoor(), python.indoor());
        addDifference(map, "outdoor", java.outdoor(), python.outdoor());
        addDifference(map, "flow", java.flow(), python.flow());
        addDifference(map, "returns", java.returns(), python.returns());
        addDifference(map, "flowSetpoint", java.flowSetpoint(), python.flowSetpoint());
        addDifference(map, "position", java.position(), python.position());
        addDifference(map, "curveFlow", java.curveFlow(), python.curveFlow());
        addDifference(map, "roomTrim", java.roomTrim(), python.roomTrim());
        addDifference(map, "overrideTrim", java.overrideTrim(), python.overrideTrim());
        addDifference(map, "deltaTrim", java.deltaTrim(), python.deltaTrim());
        addDifference(map, "delta", java.delta(), python.delta());
        addDifference(map, "deltaExpected", java.deltaExpected(), python.deltaExpected());
        addDifference(map, "demand", java.demand(), python.demand());
        addDifference(map, "effectiveSlope", java.effectiveSlope(), python.effectiveSlope());
        addDifference(map, "effectiveKp", java.effectiveKp(), python.effectiveKp());
        return map;
    }

    private static void addDifference(Map<String, Double> differences, String name, Double java, Double python) {
        if (java != null && python != null) {
            differences.put(name, java - python);
        }
    }

    private ShadowValues pythonValues(ControlInputs inputs, Map<String, Object> python) {
        return new ShadowValues(
                (String) python.get("mode"),
                (String) python.get("reason"),
                Parsing.asOptionalFloat(python.get("indoor_fused")),
                Parsing.asOptionalFloat(python.get("outdoor_filtered")),
                inputs.flow,
                inputs.ret,
                Parsing.asOptionalFloat(python.get("flow_setpoint")),
                Parsing.asOptionalFloat(python.get("position")),
                Parsing.asOptionalFloat(python.get("curve_flow")),
                Parsing.asOptionalFloat(python.get("room_trim")),
                Parsing.asOptionalFloat(python.get("override_trim")),
                Parsing.asOptionalFloat(python.get("delta_trim")),
                Parsing.asOptionalFloat(python.get("delta")),
                Parsing.asOptionalFloat(python.get("delta_expected")),
                Parsing.asOptionalFloat(python.get("demand")),
                Parsing.asOptionalFloat(python.get("effective_slope")),
                Parsing.asOptionalFloat(python.get("effective_kp")),
                (Boolean) python.get("heat_source"),
                (List<String>) python.get("flags"),
                (List<String>) python.get("degraded")
        );
    }


    private static ControlInputs controlInputs(Map<String, Object> values) {
        ControlInputs inputs = new ControlInputs(Parsing.asOptionalFloat(values.get("dt")));
        inputs.flow = Parsing.asOptionalFloat(values.get("flow"));
        inputs.ret = Parsing.asOptionalFloat(values.get("ret"));
        inputs.outdoor = Parsing.asOptionalFloat(values.get("outdoor"));
        inputs.position = Parsing.asOptionalFloat(values.get("position"));
        inputs.hour = Parsing.asOptionalFloat(values.get("hour"));

        if (values.get("indoor") instanceof List<?> sensors) {
            for (Object item : sensors) {
                Map<String, ?> sensor = Parsing.asMapping(item);
                String key = String.valueOf(sensor.get("key"));
                Double temperature = Parsing.asOptionalFloat(sensor.get("temperature"));
                inputs.indoor.add(new SensorReading(key, temperature));
            }
        }

        return inputs;
    }

    private static ShadowValues javaValues(ControlInputs inputs, ControlOutput output) {
        return new ShadowValues(
                output.mode,
                output.reason,
                output.indoorFused,
                output.outdoorFiltered,
                inputs.flow,
                inputs.ret,
                output.flowSetpoint,
                output.position,
                output.curveFlow,
                output.roomTrim,
                output.overrideTrim,
                output.deltaTrim,
                output.delta,
                output.deltaExpected,
                output.demand,
                output.effectiveSlope,
                output.effectiveKp,
                output.heatSource,
                output.flags,
                output.degraded);
    }

    private String freshness(Instant sampledAt) {
        Duration age = Duration.between(sampledAt, clock.instant());
        if (age.toSeconds() > STALE_AFTER_SECONDS) {
            return "stale";
        } else {
            return "fresh";
        }
    }

    // Senaste resultatet, eller null innan första kompletta cykeln.
    public ShadowSnapshot latest() {
        return latest;
    }

    // Lyssnaren får samma snapshot som REST och WebSocket visar.
    public void addListener(Consumer<ShadowSnapshot> listener) {
        listeners.add(listener);
    }

    // Startar polling med intervallet POLL_INTERVAL_SECONDS.
    public void start() {
        timer.scheduleWithFixedDelay(this::pollOnce, 0, POLL_INTERVAL_SECONDS, TimeUnit.SECONDS);
    }

    // Stoppar polling och frigör resurser.
    @Override
    public void close() {
        timer.shutdownNow();
    }
}
