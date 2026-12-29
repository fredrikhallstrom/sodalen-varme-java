package se.sodalen.heating.house;

import se.sodalen.heating.curve.*;
import se.sodalen.heating.estimate.Ewma;
import se.sodalen.heating.estimate.Fit;
import se.sodalen.heating.forecast.Ensemble;
import se.sodalen.heating.forecast.Forecasts;
import se.sodalen.heating.helper.Parsing;
import se.sodalen.heating.pid.Pid;
import se.sodalen.heating.pid.PidGains;
import se.sodalen.heating.pid.PidResult;
import se.sodalen.heating.valve.ValveMap;

import java.util.*;

import static se.sodalen.heating.house.Model.*;
import static se.sodalen.heating.house.Texts.*;
import static se.sodalen.heating.house.Thermal.radiatorExcess;
import static se.sodalen.heating.house.Thermal.solarIndex;
import static se.sodalen.heating.pid.Pid.bumplessIntegral;

// Den yttre slingan: vilken tilloppstemperatur huset vill ha just nu (controller.py). Kaskadreglering,
// som en shuntventil vill ha: den långsamma slingan gör väder och inomhustemperatur till ett
// börvärde för tilloppet, den snabba (pid) gör felet i det till ett ventilläge. Ett hus: håller
// tuningen och det lärda, och stegar på en timer. Steg 12 är grunden; step() och det den anropar
// kommer i steg 13-20.
public class HeatingController {

    // Klockan varje orsak till ett kallt hus väntar på (hålls på noll medan huset fortfarande är
    // under mål efter den), och inlärningskortets kod då.
    public static final Map<String, String> COLD_CLOCKS;
    public static final Map<String, String> COLD_WHY;

    // Hur _evidence_gate bedömer solen.
    public static final String SUN_RULE_LIGHT = "light";
    public static final String SUN_RULE_TERM = "term";
    public static final String SUN_RULE_NONE = "none";

    // Radiatorvarningen går upp vid Tuning.starvedShare och ner först under den här andelen av den.
    // En andel som pendlar på strecket skulle annars slå på och av varningen var och varannan cykel,
    // och pushen till föräldrarna med den.
    public static final double STARVED_RELEASE = 0.8;

    static {
        Map<String, String> clocks = new LinkedHashMap<>();
        clocks.put("sweep", "seconds_since_sweep");
        clocks.put("coast", "seconds_since_coast");
        clocks.put("shortfall", "seconds_since_shortfall");
        clocks.put("off", "seconds_since_off");
        COLD_CLOCKS = Collections.unmodifiableMap(clocks);

        Map<String, String> why = new LinkedHashMap<>();
        why.put("sweep", "sweep_cold");
        why.put("coast", "coast_cold");
        why.put("shortfall", "shortfall_cold");
        why.put("off", "off_cold");
        COLD_WHY = Collections.unmodifiableMap(why);
    }

    public Tuning tuning;
    public LearnedState state;
    // Byggnaden och prognoskällorna bor här i stället för i LearnedState, men sparas bredvid den.
    public HouseModel house;
    public Ensemble ensemble;
    public ValveMap valveMap;               // lär sig bara i bakgrunden
    public PointTable points;               // kurvtabellen
    public CurveFit tableFit = null;        // tabellens senaste anpassning; ingen före den första
    public Balance houseBalance = null;     // husmodellens balans, och nattens
    public Balance houseNightBalance = null;
    double sinceFit = Double.POSITIVE_INFINITY;     // Pythons _since_fit: sekunder sedan tabellen anpassades
    boolean starved = false;                        // Pythons _starved: om radiatorvarningen är uppe
    double burnerLead = 1800.0;                     // Pythons _burner_lead, med getattr:s standardvärde
    ControlOutput out = null;

    public HeatingController(Tuning tuning) {
        this(tuning, null, null, null, null, null);
    }                   // Pythons standardvärden: state, house, ensemble, valve_map och points None

    public HeatingController(Tuning tuning, LearnedState state, HouseModel house, Ensemble ensemble,
                             ValveMap valveMap, PointTable points) {
        this.tuning = tuning;
        if (state == null) {
            state = new LearnedState();
            state.processGain = tuning.gainReference;
        }
        this.state = state;
        if (house == null) {
            house = new HouseModel();
        }
        this.house = house;
        if (ensemble == null) {
            ensemble = new Ensemble();
        }
        this.ensemble = ensemble;
        if (valveMap == null) {
            valveMap = new ValveMap();
        }
        this.valveMap = valveMap;
        if (points == null) {
            points = new PointTable();
        }
        this.points = points;

        this.state.retune(tuning);
        this.retuneLearners();
    }                   // null ger ett nytt standardobjekt (en ny LearnedState med tuningens gainReference); sist state.retune(tuning) och retuneLearners()

    static double deadbanded(double error, double deadband) {

        if (deadband <= 0.0) {
            return error;
        }

        if (error > deadband) {
            return error - deadband;
        }

        if (error < -deadband) {
            return error + deadband;
        }

        return 0.0;
    }                   // felet som PID:en ser det: ingen zon (<= 0) → felet; utanför zonen minus zonen; i och på kanten 0

    public static double sunlightNow(ControlInputs inputs) {

        Double light = inputs.sunlight;

        if (light != null && Double.isFinite(light)) {
            return Math.max(0.0, light);
        }

        return Thermal.SUNLIGHT_PER_INDEX * solarIndex(inputs.sunElevation, inputs.cloud);
    }                   // solen på väggarna nu, kW/m2: inputs.sunlight om det är ett ändligt tal (aldrig under 0), annars SUNLIGHT_PER_INDEX * solarIndex(sunElevation, cloud)

    public static IndoorFusion fuseIndoor(List<SensorReading> readings, Tuning tuning, Double flow) {

        List<FusedSensor> details = new ArrayList<>();

        for (SensorReading reading : readings) {
            double weight = Math.max(0.0, reading.weight());
            Double value = null;
            if (reading.temperature() != null) {
                value = reading.temperature() + reading.offset();
                if (flow != null) {
                    value -= reading.stratification() * Math.max(0.0, flow - tuning.roomTarget);
                }
            }
            details.add(
                    new FusedSensor(
                            reading.key(),
                            reading.role(),
                            reading.temperature(),
                            value,
                            weight,
                            false,
                            reading.offset(),
                            reading.active(),
                            reading.featured()
                    )
            );
        }

        List<FusedSensor> contributing = new ArrayList<>();
        for (FusedSensor item : details) {
            if (item.contributed()) {
                contributing.add(item);
            }
        }

        if (contributing.isEmpty()) {
            return new IndoorFusion(null, details);
        }

        List<FusedSensor> others = new ArrayList<>();
        for (FusedSensor item : contributing) {
            if (!item.role().equals(ROLE_SOLAR)) {
                others.add(item);
            }
        }

        List<FusedSensor> pool = others.isEmpty() ? contributing : others;

        double sumWeight = 0.0;
        double sumCorrected = 0.0;
        for (FusedSensor item : pool) {
            sumWeight += item.weight();
            sumCorrected += item.corrected() * item.weight();
        }
        double reference = sumCorrected / sumWeight;

        double total = 0.0;
        double totalWeight = 0.0;

        for (int i = 0; i < details.size(); i++) {
            FusedSensor item = details.get(i);
            if (!item.contributed()) {
                continue;
            }
            double value = item.corrected();
            if (item.role().equals(ROLE_SOLAR) && !others.isEmpty()) {
                double capped = Math.min(value, reference + tuning.solarClamp);
                if (capped < value) {
                    details.set(i, new FusedSensor(
                                    item.key(),
                                    item.role(),
                                    item.raw(),
                                    item.corrected(),
                                    item.weight(),
                                    true,
                                    item.offset(),
                                    item.active(),
                                    item.featured()
                            )
                    );
                }
                value = capped;
            }
            total += value * item.weight();
            totalWeight += item.weight();
        }

        return new IndoorFusion(total / totalWeight, details);
    }                   // inomhusgivarna till ett tal: offset och skiktning per avläsning, solrummet hållet ovanifrån mot resten av huset; en FusedSensor per avläsning

    static double toward(double value, double goal, double step) {
        return value + clamp(goal - value, -step, step);
    }                   // value flyttat mot goal med högst step

    static double risingSlowly(Double last, double wanted, double dt, double seconds) {

        if (last == null || wanted <= last || seconds <= 0.0) {
            return wanted;
        }
        return last + (wanted - last) * (1.0 - Math.exp(-Math.max(0.0, dt / seconds)));
    }                   // wanted om det inte är mer än last; annars last mot wanted med tidskonstanten seconds. Inget last, eller ingen tidskonstant: wanted

    static double clamp(double value, double low, double high) {
        return Math.min(high, Math.max(low, value));
    }                   // min(high, max(low, value)); inte Math.clamp, som kastar när low > high

    public void applyTuning(Tuning tuning) {
        if (Math.abs(tuning.curveSlope - this.tuning.curveSlope) > 1e-9) {
            state.slopeTrim = 0.0;
        }

        sinceFit = Double.POSITIVE_INFINITY;
        this.tuning = tuning;
        state.retune(tuning);
        retuneLearners();
    }                   // ny tuning utan att tappa det lärda: slopeTrim nollas bara när curveSlope flyttats mer än 1e-9; sinceFit = oändligt; retune som i konstruktorn

    void retuneLearners() {

        house.retune(tuning.thermalHorizonSeconds);
        house.setDesign(
                tuning.designSpan(),
                tuning.deltaDesign,
                tuning.thermalSampleSeconds
        );
        ensemble.retune(tuning.forecastHorizonSeconds);
    }                   // house.retune(thermalHorizonSeconds), house.setDesign(designSpan(), deltaDesign, thermalSampleSeconds), ensemble.retune(forecastHorizonSeconds)

    public double burnerLeadSeconds() {
        return burnerLead;
    }                   // hur långt innan värmen behövs brännaren måste få veta; 1800 tills någon sagt annat

    public double burnerLeadSeconds(Double seconds) {
        if (seconds != null) {
            burnerLead = seconds;
        }
        return burnerLead;
    }                   // seconds sätter (null låter bli), och svaret är det som gäller

    // --- Steg 13: ute, inne, klockorna och kurvan ---------------------------------------------

    Outdoors outdoor(ControlInputs inputs, double dt, ControlOutput out) {

        Double outdoor = inputs.outdoor;
        if (outdoor == null) {
            out.degraded.add("outdoor");
            outdoor = Forecasts.outdoorFromForecast(inputs.forecast);

            if (outdoor != null) {
                out.flags.add("outdoor_forecast");
            }
        }
        Double filtered = state.outdoor.update(outdoor, dt);
        Double seasonal = state.outdoorSummer.update(outdoor, dt);

        if (filtered == null) {
            return new Outdoors(tuning.designOutdoor, tuning.designOutdoor);
        }

        return new Outdoors(filtered, seasonal != null ? seasonal : filtered);
    }                   // ute på två tidsskalor; ingen givare: degraded "outdoor" och prognosens tal med flaggan "outdoor_forecast"; aldrig mätt: designOutdoor för båda; sommaren utan värde: den filtrerade

    Indoors indoor(ControlInputs inputs, double dt, ControlOutput out) {

        IndoorFusion indoorFusion = fuseIndoor(inputs.indoor, tuning, inputs.flow);
        out.indoorReadings = indoorFusion.details();

        double contributing = 0.0;
        for (FusedSensor item : indoorFusion.details()) {
            if (item.contributed()) {
                contributing += 1;
            }
        }

        if (contributing != 0 && contributing < indoorFusion.details().size()) {
            out.flags.add("indoor_partial");
        }

        if (indoorFusion.temperature() == null) {
            out.degraded.add("indoor");
            return new Indoors(null, null);
        }


        return new Indoors(
                state.indoor.update(indoorFusion.temperature(), dt),
                state.indoorSlow.update(indoorFusion.temperature(), dt));
    }                   // fuseIndoor till out.indoorReadings; några men inte alla bidrar: flaggan "indoor_partial"; inget tal: degraded "indoor" och (null, null) utan att röra filtren; annars båda filtren uppdaterade

    void timers(ControlInputs inputs, double dt, ControlOutput out) {

        LearnedState stateValue = this.state;

        if (inputs.overrideActive || Model.EMERGENCY_KINDS.contains(inputs.emergency)) {
            stateValue.secondsSinceOverride = 0.0;
        } else {
            stateValue.secondsSinceOverride += dt;
        }

        if (inputs.targetChanged) {
            stateValue.secondsSinceTargetChange = 0.0;
        } else {
            stateValue.secondsSinceTargetChange += dt;
        }

        stateValue.secondsSinceCoast += dt;

        double light = sunlightNow(inputs);
        stateValue.sunHeat.update(light, dt);
        if (light > tuning.learnSunlight) {
            stateValue.secondsSinceSun = 0.0;
        } else {
            stateValue.secondsSinceSun += dt;
        }

        Double slow = stateValue.indoorSlow.value();
        if (slow != null && slow > tuning.roomTarget + tuning.learnOverTarget) {
            stateValue.secondsOverTarget += dt;
        } else {
            stateValue.secondsOverTarget = 0.0;
        }

        if (inputs.sweeping) {
            stateValue.secondsSinceSweep = 0.0;
        } else {
            stateValue.secondsSinceSweep += dt;
        }

        stateValue.secondsSinceShortfall += dt;
        stateValue.secondsSinceOff += dt;
        stateValue.secondsSinceFailsafe += dt;

        if (inputs.sinceFailsafe != null) {
            stateValue.secondsSinceFailsafe = Math.clamp(inputs.sinceFailsafe, 0.0, stateValue.secondsSinceFailsafe);
        }

        if (inputs.flow == null) {
            stateValue.secondsWithoutFlow += dt;
            out.degraded.add("flow");
        } else {
            stateValue.secondsWithoutFlow = 0.0;
        }

        if (inputs.ret == null) {
            out.degraded.add("return");
        }

    }                   // klockorna i state: override/nödkörning, målbyte, sparläget (bara upp), solen (sunHeat och > learnSunlight), över mål på indoorSlow, sotning, brist/av/vakthund (upp; since_failsafe drar ner, aldrig under 0), utan tillopp (degraded "flow"), retur (degraded "return")

    double curveOutdoor(Double measured, double filtered) {
        return measured == null || measured >= filtered ?
                filtered : filtered - tuning.outdoorFallLead * Math.min(filtered - measured, tuning.outdoorFallLimit);
    }                   // det ute kurvan läser: den filtrerade, och i en kallfront outdoorFallLead av vägen ner mot den mätta, högst outdoorFallLimit grader

    CurvePoint curve(double outdoor) {
        return new CurvePoint(curveFlow(outdoor, effectiveSlope(), balance()), effectiveSlope());
    }                   // curveFlow(outdoor, effectiveSlope(), balance()) och lutningen den räknade med

    public double curvature() {
        return effectiveCurvature(tuning, state);
    }                   // Model.effectiveCurvature(tuning, state)

    public double effectiveSlope() {
        return clamp(
                tuning.curveSlope + state.slopeTrim,
                tuning.slopeMin,
                tuning.slopeMax
        );
    }                   // curveSlope + state.slopeTrim, hållen mellan slopeMin och slopeMax

    public double balance() {
        return tuning.roomTarget + state.balanceShift;
    }                   // roomTarget + state.balanceShift: utetemperaturen under vilken huset behöver värme

    double curveFlow(double outdoor, double slope, double balance) {
        return Curve.supply(
                outdoor,
                tuning.roomTarget,
                tuning.designOutdoor,
                slope,
                curvature(),
                balance
        );
    }                   // Curve.supply(outdoor, roomTarget, designOutdoor, slope, curvature(), balance)

    double curveFlow(double outdoor, double slope, double balance, Double curvature) {
        return Curve.supply(
                outdoor,
                tuning.roomTarget,
                tuning.designOutdoor,
                slope,
                curvature == null ? this.curvature() : curvature,
                balance);
    }                   // samma med en given böj; null är curvature()

    public double curveAt(double outdoor) {
        return curveAt(outdoor, null, null, null);

    }                   // kurvan i bruk vid en utetemperatur, hållen till flowMin-flowMax: för att rita den

    public double curveAt(double outdoor, Double slope, Double balance, Double curvature) {

        double flow = curveFlow(
                outdoor,
                slope == null ? effectiveSlope() : slope,
                balance == null ? balance() : balance,
                curvature
        );

        return tuning.clampFlow(flow);
    }                   // samma med given lutning, balans och böj; null är den i bruk

    // --- Steg 14: deltat och radiatorvakten ------------------------------------------------------

    Delta delta(ControlInputs inputs, Double indoor, double demand, ControlOutput out) {
        return delta(inputs, indoor, demand, out, 0.0, null, null);
    }                   // Pythons _delta med standardvärdena: dt 0.0, baseFlow null, room null

    Delta delta(ControlInputs inputs, Double indoor, double demand, ControlOutput out,
                double dt, Double baseFlow, Double room) {

        if (inputs.flow == null || inputs.ret == null) {
            out.deltaQuiet = DELTA_QUIET_SENSOR;
            forgetDelta();
            return new Delta(null, null, 0.0);
        }

        double delta = inputs.flow - inputs.ret;

        if (!tuning.deltaEnabled) {
            out.deltaQuiet = DELTA_QUIET_OFF;
            forgetDelta();
            return new Delta(delta, null, 0.0);
        }

        if (demand < tuning.deltaMinDemand) {
            out.deltaQuiet = DELTA_QUIET_DEMAND;
            forgetDelta();
            return new Delta(delta, null, 0.0);
        }

        if (room == null) {
            room = indoor;
        }
        double weight = deltaWeight(
                baseFlow == null ? inputs.flow : baseFlow,
                room
        );
        out.deltaWeight = weight;
        if (weight <= 0.0) {
            out.deltaQuiet = DELTA_QUIET_LUKEWARM;
            forgetDelta();
            out.deltaReadableFrom = (
                    (room == null ? tuning.roomTarget : room) + tuning.deltaMinOvertemp
            );
            return new Delta(delta, null, 0.0);
        }

        Double scale = state.deltaScale.value();

        double expected = Math.max(
                1.0, tuning.deltaDesign * Math.min(1.2, demand) * (scale == null ? 1.0 : scale)
        );

        double trim = deltaTrim(inputs, delta, expected, weight, dt, out);

        if (indoor != null) {
            if (trim < 0.0 && indoor < tuning.roomTarget - tuning.deltaColdGuard) {
                trim = 0.0;
                out.flags.add("delta_held_cold");
            } else if (trim > 0.0 && indoor > tuning.roomTarget + tuning.deltaColdGuard) {
                trim = 0.0;
            }
        }

        return new Delta(delta, expected, trim);

    }                   // korrigeringen ur hur mycket värme radiatorerna tar; tyst (DELTA_QUIET_*) utan givare, avstängd, lågt behov eller ljummet tillopp; inneslingan har sista ordet åt båda håll

    void said(String key, boolean learning, String why, Double value) {

        if (out != null) {
            out.learning.put(key, new LearnerStatus(learning, why, value));
        }
    }                   // en lärares utlåtande den här cykeln i out.learning; utan cykel (out == null) sägs ingenting

    void forgetDelta() {

        state.deltaFilter = new Ewma(state.deltaFilter.seconds(), null);
        state.deltaTrimHeld = 0.0;
        state.secondsSettled = 0.0;
        state.secondsUnsettled = 0.0;

    }                   // deltafiltret tomt, den hållna korrigeringen 0, settled och unsettled 0

    double deltaTrim(ControlInputs inputs, double delta, double expected, double weight, double dt, ControlOutput out) {

        if (state.secondsSinceStop < tuning.deltaWarmupSeconds) {
            state.deltaFilter = new Ewma(tuning.deltaFilterSeconds, null);
            state.deltaTrimHeld = 0.0;
            state.secondsSettled = 0.0;
            out.deltaWarmingLeft = tuning.deltaWarmupSeconds - state.secondsSinceStop;
            out.flags.add("delta_warming");
            return 0.0;
        }

        Double setpoint = state.lastFlowSetpoint;

        if (setpoint != null && Math.abs(inputs.flow - setpoint) <= tuning.deltaSettleBand) {
            state.secondsSettled += dt;
        } else {
            state.secondsSettled = 0.0;
        }

        if (state.secondsSettled < tuning.deltaSettleSeconds) {
            state.secondsUnsettled += dt;
            if (state.secondsUnsettled >= tuning.deltaHoldMaxSeconds) {
                state.deltaFilter = new Ewma(tuning.deltaFilterSeconds, null);
                state.deltaTrimHeld = 0.0;
                return 0.0;
            }
            out.flags.add("delta_held_moving");
            out.deltaRead = state.deltaFilter.value();
            return state.deltaTrimHeld;
        }

        state.secondsUnsettled = 0.0;
        double read = state.deltaFilter.update(delta, dt);
        out.deltaRead = read;
        state.deltaTrimHeld = weight * clamp(
                -tuning.deltaGain * (expected - read),
                -tuning.deltaLowerLimit,
                tuning.deltaRaiseLimit
        );

        return state.deltaTrimHeld;
    }                   // korrigeringen, dömd bara när tilloppet står stilla; uppvärmning efter stopp: 0 och "delta_warming"; på väg: den hållna, i högst deltaHoldMaxSeconds

    void watchRadiators(String mode, Double indoor, Double delta, Double expected, double dt, ControlOutput out) {
        watchRadiators(mode, indoor, delta, expected, dt, out, false);
    }                   // Pythons _watch_radiators med sweeping False

    void watchRadiators(String mode, Double indoor, Double delta, Double expected, double dt, ControlOutput out,
                        boolean sweeping) {
        boolean judged = MODE_HEATING.equals(mode)
                && !sweeping
                && state.secondsSinceSweep >= tuning.learnAfterOverrideSeconds
                && out.deltaWeight >= 1.0
                && indoor != null
                && delta != null
                && expected != null;

        Boolean held = null;

        if (judged) {
            held = expected - delta >= tuning.starvedMargin * expected
                    && indoor < tuning.roomTarget - tuning.deltaColdGuard;
        }

        state.starved.update(held, dt);
        double line = tuning.starvedShare * (starved ? STARVED_RELEASE : 1.0);
        starved = state.starved.hours() >= tuning.starvedMinHours
                && (state.starved.share() == null ? 0.0 : state.starved.share()) >= line;
        out.radiatorsStarved = starved;
        if (out.radiatorsStarved) {
            out.flags.add("radiators_starved");
        }


    }                   // radiatorer som tar för lite värme ur ett kallt hus; döms bara i värmeläge, utan sotning, med fullt deltavikt; varningen upp vid starvedShare, ned först under STARVED_RELEASE av den

    double deltaWeight(double supply, Double room) {
        double over = supply - (room == null ? tuning.roomTarget : room);
        if (tuning.deltaFade <= 0.0) {
            return over >= tuning.deltaMinOvertemp ? 1.0 : 0.0;
        }

        return clamp((over - tuning.deltaMinOvertemp) / tuning.deltaFade, 0.0, 1.0);
    }                   // hur mycket deltat är värt, 0 till 1, ur tilloppet över rummet: en ramp över deltaFade från deltaMinOvertemp; deltaFade <= 0 är en brytare

    // --- Steg 15: läget och värmekällan -----------------------------------------------------------

    String mode(ControlInputs inputs, double outdoorSummer, Double indoor) {

        if (!inputs.heatingEnabled) {
            state.summerStopped = false;
            state.warmStopped = false;
            return MODE_OFF;
        }

        if (state.summerStopped) {
            if (outdoorSummer < tuning.summerOutdoor - tuning.summerHysteresis) {
                state.summerStopped = false;
            }
        } else if (outdoorSummer >= tuning.summerOutdoor) {
            state.summerStopped = true;
        }

        if (state.summerStopped) {
            return MODE_SUMMER;
        }

        if (indoor == null) {
            state.warmStopped = false;
        } else if (state.warmStopped) {
            if (indoor < tuning.roomTarget + tuning.warmStopMargin - tuning.warmStopHysteresis) {
                state.warmStopped = false;
            }
        } else if (indoor > tuning.roomTarget + tuning.warmStopMargin) {
            state.warmStopped = true;
        }

        if (state.warmStopped) {
            return MODE_WARM;
        }

        if (inputs.flow == null) {
            if (state.secondsWithoutFlow >= tuning.failsafeAfterSeconds) {
                return MODE_FAILSAFE;
            }
            return MODE_HOLD;
        }

        return MODE_HEATING;
    }                   // vilket stopp som gäller, om något: MODE_OFF, MODE_SUMMER (dygnssnittet med hysteres), MODE_WARM (inne över mål + marginal, med hysteres), MODE_FAILSAFE/MODE_HOLD utan tilloppsgivare, annars MODE_HEATING

    Double coldBoilerCap(ControlInputs inputs) {

        if (tuning.coldBoilerBand <= 0.0 || inputs.boiler == null || inputs.boilerLimit == null) {
            return null;
        }

        double over = inputs.boiler - inputs.boilerLimit - tuning.coldBoilerClearance;
        if (over >= tuning.coldBoilerBand) {
            return null;
        }

        double floor = clamp(tuning.coldBoilerFloor, 0.0, 100.0);

        return floor + (100.0 - floor) * clamp(over / tuning.coldBoilerBand, 0.0, 1.0);
    }                   // pannskyddet: hur långt ventilen får öppna i procent för pannans skull, null när pannan är varm nog (eller band <= 0, eller boiler/boilerLimit saknas); en linje från coldBoilerFloor till 100 över coldBoilerBand

    boolean boilerOverheated(Double boiler) {

        if (boiler != null) {
            if (boiler >= tuning.boilerMax) {
                state.boilerOverheated = true;
            } else if (boiler <= tuning.boilerMaxRelease) {
                state.boilerOverheated = false;
            }
        }

        return state.boilerOverheated;
    }                   // för het för brännaren: slår till vid boilerMax, släpper vid boilerMaxRelease, hålls genom en saknad mätning

    boolean heatSource(String mode, double dt, boolean hotWater, ControlOutput out) {
        return heatSource(mode, dt, hotWater, out, false);
    }                   // Pythons _heat_source med sweeping False

    boolean heatSource(String mode, double dt, boolean hotWater, ControlOutput out, boolean sweeping) {

        boolean stopped = MODES_STOPPED.contains(mode);
        if (stopped) {
            state.secondsStopped += dt;
        } else {
            state.secondsStopped = 0.0;
        }

        if (state.boilerOverheated) {
            out.flags.add("boiler_overheat");
            return false;
        }

        if (sweeping) {
            out.flags.add("sweeping");
            return false;
        }

        if (hotWater) {
            out.flags.add("hot_water");
            out.burnerForHotWater = !burnerForHeating(mode, out, stopped);
            return true;
        }

        if (MODE_WARM.equals(mode) && out.coastBurner) {
            out.flags.add("coast_burner");
        }

        return burnerForHeating(mode, out, stopped);
    }                   // ska brännaren gå: secondsStopped räknas i stoppade lägen; överhettad panna ("boiler_overheat") och sotning ("sweeping") går före allt, varmvattnet ("hot_water") före varje stopp, sedan burnerForHeating

    boolean burnerForHeating(String mode, ControlOutput out, boolean stopped) {

        if (MODE_COAST.equals(mode)) {
            return !out.coastBurner;
        }

        if (!stopped) {
            return true;
        }

        if (MODE_WARM.equals(mode) && out.coastBurner) {
            return false;
        }

        boolean maySwitchOff = (MODE_SUMMER.equals(mode) && tuning.heatSourceOffInSummer)
                || (MODE_WARM.equals(mode) && tuning.heatSourceOffWhenIdle)
                || (MODE_OFF.equals(mode) && tuning.heatSourceOffWhenDisabled);

        if (!maySwitchOff) {
            return true;
        }

        return state.secondsStopped < tuning.heatSourceOffDelay;
    }                   // vill radiatorerna ha brännaren, varmvattnet oräknat: coast = inte coastBurner; inte stoppat = ja; varm med coastBurner = nej; får stängas av enligt inställningen för läget, och först efter heatSourceOffDelay

    // --- Steg 16: utrullningen ---------------------------------------------------------------------

    String coast(ControlInputs inputs, Double indoor, String mode, ControlOutput out) {

        if (!tuning.coastEnabled || indoor == null || inputs.forecast == null || inputs.forecast.isEmpty()) {
            state.coasting = false;
            return mode;
        }

        List<Forecast> weather = new ArrayList<>();
        for (Forecast forecast : inputs.forecast) {
            if (forecast.hours() <= tuning.coastHorizonHours) {
                weather.add(forecast);
            }
        }

        if (weather.isEmpty()) {
            return mode;
        }

        String why = distrust();
        out.coastTrust = why;
        if (!why.isEmpty()) {
            state.coasting = false;
            out.coastAllowance = tuning.coastLearningBand;
            out.coastMargin = Math.max(tuning.coastComfortBand, tuning.coastLearningBand);
            return mode;
        }

        double spread = house.driftUncertainty(indoor, weather.getFirst().conditions());
        Double reach = house.reach(indoor, weather.getFirst().conditions());
        double allowance = 0.0;
        if (reach == null) {
            allowance = tuning.coastLearningBand;
        } else if (tuning.coastUnknownReach > 0.0) {
            double share = Math.min(1.0, Math.max(0.0, reach) / tuning.coastUnknownReach);
            allowance = tuning.coastLearningBand * share;
        }

        out.coastUncertainty = spread;
        out.coastReach = reach;
        out.coastAllowance = allowance;

        double margin = Math.max(tuning.coastComfortBand, allowance);
        out.coastMargin = margin;

        Outlook outlook = house.outlook(
                indoor,
                tuning.roomTarget - margin,
                weather,
                tuning.coastConfidence
        );

        out.coastKnown = outlook.known();
        out.coastHours = outlook.hours();

        if (!outlook.known()) {
            state.coasting = false;
            return mode;
        }

        double held = outlook.holds() ? Double.POSITIVE_INFINITY : (outlook.hours() != null ? outlook.hours() : 0.0);

        double lead = tuning.shuntLeadSeconds;
        double needed = state.coasting ? lead : lead + tuning.coastHysteresisSeconds;
        out.coastShuntThreshold = needed / 3600.0;
        out.coastTurnHours = outlook.turnsAt();

        boolean bridges = outlook.turnsAt() != null || !tuning.coastBridgeOnly;
        out.coastShunt = bridges && held > needed / 3600;

        double burnerCost = burnerLeadSeconds() + tuning.heatSourceOffDelay;
        if (!state.coasting) {
            burnerCost += tuning.coastHysteresisSeconds;
        }
        out.coastBurnerThreshold = burnerCost / 3600.0;
        out.coastBurner = held > burnerCost / 3600.0;

        if (!MODE_HEATING.equals(mode)) {
            state.coasting = false;
            return mode;
        }

        boolean may = state.coasting
                || (indoor >= tuning.roomTarget
                && !(out.coastShunt && learningHold(inputs, out)));

        state.coasting = out.coastShunt && may;
        if (state.coasting) {
            out.flags.add("coast");
            return MODE_COAST;
        }

        return mode;
    }                   // ska huset lämnas att rulla på det det har: en prognos läst på två horisonter (shunten och brännaren); räknas ut i varje läge, men bara från heating blir svaret MODE_COAST, annars mode oförändrat

    String distrust() {

        double hours = house.observedHours();
        double needed = tuning.coastMinHours;

        if (hours < needed) {
            return String.format("%.0f av %.0f h data", Math.rint(hours), Math.rint(needed));
        }

        Boolean cools = house.coolsWhenLeftAlone();
        if (cools == null) {
            return "för lite data";
        }

        if (!cools || house.lossOnFloor()) {
            return "för lite varierad data för att lita på modellen än";
        }

        return "";
    }                   // varför husmodellen inte får bestämma än, på svenska, eller "" när den får: för få timmar, för lite data, för lite varierad data

    boolean learningHold(ControlInputs inputs, ControlOutput out) {

        Double outdoor = state.outdoor.value();

        if (outdoor == null) {
            return false;
        }

        double hours = points.hoursAt(outdoor, inputs.hour);
        if (hours >= tuning.coastLearningCellHours) {
            return false;
        }

        if (state.secondsLearningHold >= tuning.coastLearningHoldMaxSeconds) {
            return false;
        }

        String cell = points.keyAt(outdoor, inputs.hour);
        if (!cell.equals(state.learningHoldCell)) {
            state.learningHoldCell = cell;
            state.learningHoldBase = hours;
        }

        double left = tuning.coastLearningHoldSeconds - (hours - state.learningHoldBase) * 3600.0;
        if (left <= 0.0) {
            return false;
        }
        state.secondsLearningHold += Math.max(0.0, inputs.dt);
        out.coastLearningHold = left;
        out.flags.add("learning_hold");

        return true;
    }                   // inlärningsspärren: om ett sparläge som får börja ska vänta på kurvtabellen (coastLearningHoldSeconds); räknar väntan medan den håller

    void observeHouse(ControlInputs inputs, Double indoor, Double delta, double dt) {

        Conditions conditions = conditions(inputs);
        if (indoor == null || conditions == null) {
            said(LEARN_HOUSE, false, indoor == null ? "no_indoor" : "no_outdoor", null);
        } else {
            said(LEARN_HOUSE, true, "", house != null ? house.observedHours() : null);
        }

        house.observe(
                indoor,
                conditions,
                delta != null ? delta : 0.0,
                dt,
                tuning.thermalSampleSeconds,
                radiatorExcess(inputs.flow, inputs.ret, indoor),
                night(inputs)
        );
    }                   // låter husmodellen se cykeln: varje cykel, inte bara de med värmen av; LEARN_HOUSE-utlåtandet före observe

    boolean night(ControlInputs inputs) {

        if (inputs.hour == null || inputs.sunElevation == null) {
            return false;
        }

        double start = tuning.nightStartHour;
        double end = tuning.nightEndHour;

        double hour = inputs.hour % 24.0;
        if (hour < 0.0) {
            hour += 24.0;
        }

        boolean inWindow = start < end ? start <= hour && hour < end : (hour >= start || hour < end);

        return (inWindow
                && inputs.sunElevation <= 0.0
                && state.secondsSinceSun >= tuning.learnAfterSunSeconds
        );
    }                   // natt för husmodellens nattbalans: i fönstret nightStartHour-nightEndHour, solen nere och huset förbi solens värme; inte utan klocka eller sol

    Conditions conditions(ControlInputs inputs) {

        if (inputs.outdoor == null) {
            return null;
        }

        return new Conditions(inputs.outdoor, inputs.wind, inputs.windBearing, sunlightNow(inputs), inputs.hour);
    }                   // vädret nu som modellen vill ha det, med sunlightNow och klockan; null utan utegivare

    // --- Steg 17: inre loopen och ventilkommandot ---------------------------------------------------

    void shadowValveMap(ControlInputs inputs, String mode, double flowSetpoint, double dt, ControlOutput out) {

        valveMap.observe(inputs.position, inputs.flow, inputs.ret, inputs.boiler, dt);

        if (inputs.position == null || inputs.flow == null || inputs.ret == null || inputs.boiler == null) {
            said(LEARN_VALVE_MAP, false, "no_data", null);
        } else {
            said(LEARN_VALVE_MAP, true, "", null);
        }

        if (!mode.equals(MODE_HEATING)) {
            return;
        }

        Double predicted = valveMap.positionFor(flowSetpoint, inputs.ret, inputs.boiler);
        out.valveMapPosition = predicted;

        if (
                valveMap.settled()
                        && inputs.flow != null
                        && Math.abs(inputs.flow - flowSetpoint) <= 0.5
        ) {
            valveMap.score(predicted, inputs.position, dt);
        }

    }                   // lär ventilkartan varje cykel (LEARN_VALVE_MAP: no_data när något saknas), frågar den bara i heating och poängsätter när ventilen stått still och tilloppet ligger inom 0,5 K av börvärdet

    void feedForward(ControlInputs inputs, double flowSetpoint) {

        Double mapped = null;
        if (tuning.valveFeedforwardGain > 0.0) {
            mapped = valveMap.positionFor(flowSetpoint, inputs.ret, inputs.boiler);
        }

        if (mapped != null && state.lastFeedforward != null) {
            state.integral += clamp(
                    tuning.valveFeedforwardGain * (mapped - state.lastFeedforward),
                    -tuning.valveFeedforwardStep,
                    tuning.valveFeedforwardStep
            );
        }
        state.lastFeedforward = mapped;

    }                   // flyttar integralen med ändringen i vad ventilkartan säger, högst valveFeedforwardStep per cykel; inget utan svar, och nästa svar börjar om i stället för att kliva över luckan

    String innerMode(ControlInputs inputs, String mode, String emergency) {

        if (!MODE_EMERGENCY.equals(mode) || EMERGENCY_VALVE.equals(emergency)) {
            return mode;
        }

        if (inputs.flow == null) {
            if (state.secondsWithoutFlow >= tuning.failsafeAfterSeconds) {
                return MODE_FAILSAFE;
            }
            return MODE_HOLD;
        }

        return MODE_HEATING;
    }                   // läget den inre slingan kör i: sig självt, utom nödkörning med fast tillopp som blir heating, eller hold/failsafe utan tilloppsgivare

    Inner innerLoop(ControlInputs inputs, String mode, double flowSetpoint, double controlDt) {
        return innerLoop(inputs, mode, flowSetpoint, controlDt, null);
    }                   // Pythons cap=None

    Inner innerLoop(ControlInputs inputs, String mode, double flowSetpoint, double controlDt, Double cap) {

        double top = cap == null ? 100.0 : clamp(cap, 0.0, 100.0);

        if (MODES_STOPPED.contains(mode)) {
            state.integral = 0.0;
            state.lastFeedforward = null;
            state.needsReseed = true;
            state.lastFlow = inputs.flow;
            return new Inner(0.0, null, 0.0);
        }

        if (MODE_FAILSAFE.equals(mode)) {
            state.integral = 0.0;
            state.lastFeedforward = null;
            state.needsReseed = true;
            state.lastFlow = null;
            return new Inner(tuning.failsafePosition, null, 0.0);
        }

        if (MODE_EMERGENCY.equals(mode)) {
            state.integral = 0.0;
            state.needsReseed = true;
            state.lastFlow = inputs.flow;
            return new Inner(clamp(tuning.emergencyPosition, 0.0, 100.0), null, 0.0);
        }

        if (MODE_HOLD.equals(mode)) {
            if (state.secondsWithoutFlow >= tuning.reseedAfterSeconds) {
                state.needsReseed = true;
            }

            state.lastFlow = null;
            Double held = state.position;
            if (held == null) {
                held = tuning.failsafePosition;
            }
            return new Inner(held, null, 0.0);
        }

        double flow = inputs.flow;

        double wantedKp = tuning.pidKp * clamp(
                tuning.gainReference / Math.max(0.05, valveGain(inputs)),
                tuning.gainScaleMin,
                tuning.gainScaleMax
        );

        if (state.needsReseed || state.position == null) {
            state.lastKp = null;
        }

        double effectiveKp = risingSlowly(state.lastKp, wantedKp, controlDt, tuning.kpRiseSeconds);
        state.lastKp = effectiveKp;

        if (state.needsReseed || state.position == null) {
            state.resumePosition = Math.min(top, resumePosition(inputs, flowSetpoint));
            state.resumeHoldLeft = tuning.resumeHoldSeconds;
            state.integral = bumplessIntegral(state.resumePosition);
            state.needsReseed = false;
            state.lastFlow = flow;
        }

        if (state.resumeHoldLeft > 0.0 && state.resumePosition != null) {
            state.resumeHoldLeft = Math.max(0.0, state.resumeHoldLeft - controlDt);
            if (flow < flowSetpoint && state.resumeHoldLeft > 0.0) {
                state.lastFlow = flow;
                state.lastFeedforward = null;
                return new Inner(Math.min(top, state.resumePosition), flowSetpoint - flow, effectiveKp);
            }
            state.resumeHoldLeft = 0.0;
            state.integral = clamp(
                    state.resumePosition - effectiveKp * deadbanded(flowSetpoint - flow, tuning.pidDeadband),
                    -100.0,
                    100.0
            );
            state.lastFlow = flow;
        }

        feedForward(inputs, flowSetpoint);

        PidResult result = Pid.step(
                flowSetpoint,
                flow,
                state.lastFlow,
                state.integral,
                controlDt,
                new PidGains(effectiveKp,
                        tuning.pidTi,
                        tuning.pidTd,
                        tuning.pidDeadband,
                        0.0,
                        top)
        );

        state.integral = result.integral();
        state.lastFlow = flow;

        return new Inner(result.output(), result.error(), effectiveKp);
    }                   // ventilläget den här cykeln: stoppade lägen 0, failsafe, emergency och hold fasta, annars PID med återstarten (resumePosition, väntan på vattnet) och framkopplingen; cap är det mesta ventilen får öppna

    double valveGain(ControlInputs inputs) {

        if (tuning.valveMapGain && inputs.boiler != null && inputs.ret != null) {
            Double position = state.position != null ? state.position : inputs.position;
            Double mapped = valveMap.gainAt(position, inputs.boiler - inputs.ret);
            if (mapped != null) {
                return mapped;
            }
        }

        return state.processGain;
    }                   // K tillopp per % slag där ventilen står: kartan när den kan (valveMapGain), annars state.processGain

    double resumePosition(ControlInputs inputs, double flowSetpoint) {

        if (inputs.position != null && !state.needsReseed) {
            return clamp(inputs.position, 0.0, 100.0);
        }

        Double mapped = valveMap.positionFor(flowSetpoint, inputs.ret, inputs.boiler);
        if (mapped != null) {
            return clamp(mapped, 0.0, 100.0);
        }

        if (inputs.ret != null && state.processGain > 0.05) {
            return clamp(
                    (flowSetpoint - inputs.ret) / state.processGain,
                    0.0,
                    tuning.resumePositionMax
            );
        }

        if (inputs.position != null) {
            return clamp(inputs.position, 0.0, 100.0);
        }

        return 0.0;
    }                   // var slingan startar utan integral att lita på: rapporterat läge i drift, annars kartan, annars förstärkningen (högst resumePositionMax), annars rapporterat läge, annars 0

    Double command(double target, Double reported, double dt, ControlOutput out) {

        double wanted = Math.rint(clamp(target, 0.0, 100.0));
        boolean atEnd = wanted <= 0.0 || wanted >= 100.0;


        if (state.position == null) {
            state.secondsAdrift = 0.0;
            state.position = wanted;
            return wanted;
        }

        if (
                reported == null
                        || Math.abs(reported - state.position) < tuning.positionDriftLimit
        ) {
            state.secondsAdrift = 0.0;
        } else {
            state.secondsAdrift += dt;
        }

        boolean moved = Math.abs(wanted - state.position)
                >= tuning.minPositionStep
                || (atEnd && wanted != state.position);

        boolean aDrift = state.secondsAdrift >= tuning.positionDriftSeconds;
        if (aDrift) {
            out.flags.add("valve_adrift");
        }

        if (moved || aDrift) {
            state.secondsAdrift = 0.0;
            state.position = wanted;
            return wanted;
        }

        return null;
    }                   // läget att skicka, eller null för att lämna ventilen: dödband mot senaste kommandot, ändlägena exakt, en ventil på drift sänds om efter positionDriftSeconds

    // --- Steg 18: inlärningen och dess grindar ---

    boolean fellShort(String mode, ControlInputs inputs, Double flowSetpoint) {
        return fellShort(mode, inputs, flowSetpoint, null);
    }                   // cap = None, _fell_short

    boolean fellShort(String mode, ControlInputs inputs, Double flowSetpoint, Double cap) {

        if (!MODE_HEATING.equals(mode) || flowSetpoint == null || inputs.flow == null) {
            return false;
        }

        double position = inputs.position != null ? inputs.position : state.position;
        double top = cap == null ? 100.0 : cap;

        return (position >= top - tuning.learnPositionMargin && flowSetpoint - inputs.flow > tuning.learnMaxFlowError);
    }                   // _fell_short

    boolean warming(Double indoor, Double indoorSlow) {
        double span = (state.indoorSlow.seconds() - state.indoor.seconds()) / 3600.0;
        if (indoor == null || indoorSlow == null || span <= 0.0) {
            return false;
        }

        return (indoor - indoorSlow) / span >= tuning.learnTargetWarming;
    }                   // _warming

    void coldUntilTarget(String mode, ControlInputs inputs, Double indoor, Double indoorSlow,
                         double dt, ControlOutput out) {
        String cause = null;
        if (inputs.sweeping) {
            cause = "sweep";
        } else if (MODE_COAST.equals(mode)) {
            cause = "coast";
        } else if (fellShort(mode, inputs, out.flowSetpoint, out.coldBoilerCap)) {
            cause = "shortfall";
            state.secondsSinceShortfall = 0.0;
        } else if (MODE_OFF.equals(mode)) {
            cause = "off";
            state.secondsSinceOff = 0.0;
        } else {
            cause = null;
        }

        if (cause != null) {
            state.secondsCold = 0.0;
            state.coldAfter = cause;
            return;
        }

        if (state.coldAfter == null) {
            return;
        }

        state.secondsCold += dt;

        if (indoor != null && indoor >= tuning.roomTarget
                || (state.secondsCold >= tuning.learnTargetWaitMaxSeconds && !warming(indoor, indoorSlow))) {
            state.coldAfter = null;
        } else {
            switch (state.coldAfter) {
                case "sweep":
                    state.secondsSinceSweep = 0.0;
                    break;
                case "coast":
                    state.secondsSinceCoast = 0.0;
                    break;
                case "shortfall":
                    state.secondsSinceShortfall = 0.0;
                    break;
                case "off":
                    state.secondsSinceOff = 0.0;
                    break;
            }
        }
    }                   // _cold_until_target

    Gate evidenceGate(ControlInputs inputs, double dt, double demand, Double indoorSlow,
                      double flowSetpoint, double position) {
        return evidenceGate(inputs, dt, demand, indoorSlow, flowSetpoint, position, SUN_RULE_LIGHT);
    }                   // sun_rule = SUN_RULE_LIGHT

    Gate evidenceGate(ControlInputs inputs, double dt, double demand, Double indoorSlow,
                      double flowSetpoint, double position, String sunRule) {
        double settle = tuning.learnAfterOverrideSeconds;

        if (dt <= 0.0 || indoorSlow == null) {
            return new Gate("no_indoor", null);
        }

        if (out != null && out.indoorReadings.stream().anyMatch(reading ->
                reading.active() && reading.weight() > 0.0 && reading.corrected() == null)) {
            return new Gate("indoor_partial", null);
        }

        if (inputs.outdoor == null) {
            return new Gate("no_outdoor", null);
        }
        if (inputs.overrideActive) {
            return new Gate("override", null);
        }
        if (state.secondsSinceOverride < settle) {
            return new Gate("after_override", settle - state.secondsSinceOverride);
        }

        if (inputs.sweeping) {
            return new Gate("sweeping", null);
        }
        if (state.coldAfter != null) {
            return new Gate(COLD_WHY.get(state.coldAfter), null);
        }
        if (state.secondsSinceSweep < settle) {
            return new Gate("after_sweep", settle - state.secondsSinceSweep);
        }
        if (state.secondsSinceShortfall < settle) {
            return new Gate("after_shortfall", settle - state.secondsSinceShortfall);
        }
        if (state.secondsSinceOff < settle) {
            return new Gate("after_off", settle - state.secondsSinceOff);
        }
        if (state.secondsSinceCoast < settle) {
            return new Gate("after_coast", settle - state.secondsSinceCoast);
        }
        if (state.secondsSinceFailsafe < settle) {
            return new Gate("after_failsafe", settle - state.secondsSinceFailsafe);
        }
        if (indoorSlow > tuning.roomTarget + tuning.learnAfterFailsafeWarm
                && state.secondsSinceFailsafe < tuning.learnAfterFailsafeMaxSeconds) {
            return new Gate("failsafe_warm",
                    tuning.learnAfterFailsafeMaxSeconds - state.secondsSinceFailsafe);
        }

        double held = state.sunHeat.value() == null ? 0.0 : state.sunHeat.value();
        boolean skipSun = SUN_RULE_NONE.equals(sunRule)
                || (SUN_RULE_TERM.equals(sunRule)
                && state.sunTerm.known(demand, held, tuning.learnSunError));

        if (!skipSun) {
            if (state.secondsSinceSun <= 0.0) {
                return new Gate("sun", null);
            }
            if (state.secondsSinceSun < tuning.learnAfterSunSeconds) {
                return new Gate("after_sun", tuning.learnAfterSunSeconds - state.secondsSinceSun);
            }
            if (indoorSlow > tuning.roomTarget + tuning.learnAfterSunWarm
                    && state.secondsSinceSun < tuning.learnAfterSunMaxSeconds) {
                return new Gate("sun_warm", tuning.learnAfterSunMaxSeconds - state.secondsSinceSun);
            }
        }

        if (indoorSlow > tuning.roomTarget + tuning.learnOverTarget
                && state.secondsOverTarget < tuning.learnOverTargetMaxSeconds) {
            return new Gate("over_target", tuning.learnOverTargetMaxSeconds - state.secondsOverTarget);
        }
        if (state.secondsSinceTargetChange < tuning.learnSettleSeconds) {
            return new Gate("target_changed", tuning.learnSettleSeconds - state.secondsSinceTargetChange);
        }
        if (demand < tuning.learnMinDemand) {
            return new Gate("low_demand", null);
        }
        if (inputs.flow == null || Math.abs(flowSetpoint - inputs.flow) > tuning.learnMaxFlowError) {
            return new Gate("flow_off", null);
        }
        if (!(tuning.learnPositionMargin <= position
                && position <= 100.0 - tuning.learnPositionMargin)) {
            return new Gate("valve_end", null);
        }

        return new Gate("", null);
        // _evidence_gate
    }

    boolean evidenceGatesOpen(ControlInputs inputs, double dt, double demand, Double indoorSlow,
                              double flowSetpoint, double position) {

        Gate result = evidenceGate(inputs, dt, demand, indoorSlow, flowSetpoint, position);
        return result.why().isEmpty();
    }                   // _evidence_gates_open

    boolean mayLearn(ControlInputs inputs, double dt, double demand, Double indoorSlow,
                     double flowSetpoint, double position) {

        if (!tuning.learnEnabled) {
            return false;
        }

        return evidenceGatesOpen(inputs, dt, demand, indoorSlow, flowSetpoint, position);
    }                   // _may_learn

    void raiseCurveAt(double outdoor, double supply, boolean slopeToo) {

        double slope = effectiveSlope();
        double balance = balance();
        if (supply > 0.0) {
            outdoor = Math.min(outdoor, balance - 1.0);
        }

        double perBalance = curveFlow(outdoor, slope, balance + 0.5)
                - curveFlow(outdoor, slope, balance - 0.5);
        double perSlope = (curveFlow(outdoor, slope + 0.01, balance)
                - curveFlow(outdoor, slope - 0.01, balance)) / 0.02;
        double weightBalance = Math.pow(perBalance * tuning.learnBalanceScale, 2.0);
        double weightSlope = slopeToo
                ? Math.pow(perSlope * tuning.learnSlopeScale, 2.0)
                : 0.0;
        double room = weightBalance + Math.pow(perSlope * tuning.learnSlopeScale, 2.0);

        if (room <= 0.0) {
            return;
        }

        if (perBalance != 0.0) {
            state.balanceShift = clamp(
                    state.balanceShift + supply * perBalance
                            * Math.pow(tuning.learnBalanceScale, 2.0) / room,
                    tuning.balanceShiftMin,
                    tuning.balanceShiftMax
            );
        }

        if (weightSlope > 0.0) {
            state.slopeTrim = clamp(
                    state.slopeTrim + supply * perSlope
                            * Math.pow(tuning.learnSlopeScale, 2.0) / room,
                    tuning.slopeMin - tuning.curveSlope,
                    tuning.slopeMax - tuning.curveSlope
            );
        }
    }                   // _raise_curve_at

    void learnOffsetAndSlope(double demand, double error, double dt) {

        double hours = dt / 3600.0;
        state.curveFit.add(demand, error, dt);
        state.levelFit.add(demand, error, 0.0);

        Fit fit = state.curveFit.fit(tuning.learnMinVariance);
        double levelOutdoor = tuning.roomTarget - state.levelFit.meanX() * tuning.designSpan();
        raiseCurveAt(
                levelOutdoor,
                tuning.learnOffsetRate * hours * tuning.roomGain * state.levelFit.meanY(),
                true
        );

        if (fit.identifiable()) {
            double needed = tuning.roomGain * fit.slope() / tuning.designSpan();
            double before = state.slopeTrim;
            double meanOutdoor = tuning.roomTarget - state.curveFit.meanX() * tuning.designSpan();
            double held = curveFlow(meanOutdoor, effectiveSlope(), balance());
            double pull = Math.min(1.0, tuning.learnSlopePull * hours) * before;
            state.slopeTrim = clamp(
                    before - pull + tuning.learnSlopeRate * hours * needed,
                    tuning.slopeMin - tuning.curveSlope,
                    tuning.slopeMax - tuning.curveSlope
            );

            double moved = curveFlow(meanOutdoor, effectiveSlope(), balance());
            if (moved != held) {
                raiseCurveAt(meanOutdoor, held - moved, false);
            }
        }
    }                   // _learn_offset_and_slope

    void learnFromSaturatedOffset(double error, double dt) {

        boolean stuck = state.balanceShift <= tuning.balanceShiftMin + 1e-6
                && state.secondsWarm >= tuning.learnWarmTrapSeconds;
        if (stuck) {
            state.secondsOffsetSaturated += dt;
        } else {
            state.secondsOffsetSaturated = 0.0;
        }

        if (state.secondsOffsetSaturated >= tuning.learnSaturatedSeconds) {
            state.slopeTrim = clamp(
                    state.slopeTrim
                            + tuning.learnSaturatedSlopeRate
                            * (state.secondsOffsetSaturated / 3600.0)
                            * tuning.roomGain
                            * error
                            / tuning.designSpan(),
                    tuning.slopeMin - tuning.curveSlope,
                    tuning.slopeMax - tuning.curveSlope
            );
            state.secondsOffsetSaturated = 0.0;
        }
    }                   // _learn_from_saturated_offset

    public String tableStatus() {

        if (!tuning.tableLearning) {
            return TABLE_SWITCHED_OFF;
        }
        if (!tuning.learnEnabled) {
            return TABLE_LEARNING_OFF;
        }
        if (tableFit == null) {
            return TABLE_NO_FIT;
        }
        if (!tableFit.steerable()) {
            return TABLE_NO_CHAIN;
        }

        return TABLE_STEERS;
    }                   // table_status

    public boolean tableSteers() {
        return TABLE_STEERS.equals(tableStatus());
    }                   // table_steers

    void learn(ControlInputs inputs, double dt, double demand, Double indoorSlow,
               double flowSetpoint, double position) {

        double held = state.sunHeat.value() == null ? 0.0 : state.sunHeat.value();
        Gate gate;

        if (tuning.learnSunTerm) {
            Gate baseGate = evidenceGate(inputs, dt, demand, indoorSlow,
                    flowSetpoint, position, SUN_RULE_NONE);
            if (!baseGate.why().isEmpty()) {
                said(LEARN_SUN, false, baseGate.why(), baseGate.left());
            } else {
                state.sunTerm.observe(demand, held, tuning.roomTarget - indoorSlow, dt);
                Double share = state.sunTerm.share(demand);
                if (share == null) {
                    said(LEARN_SUN, true, "sun_term_hours", (double) state.sunTerm.hours);
                } else {
                    said(LEARN_SUN, true, "", share);
                }
            }
            gate = evidenceGate(inputs, dt, demand, indoorSlow,
                    flowSetpoint, position, SUN_RULE_TERM);
        } else {
            said(LEARN_SUN, false, "off", null);
            gate = evidenceGate(inputs, dt, demand, indoorSlow, flowSetpoint, position);
        }

        if (!tuning.learnEnabled) {
            gate = new Gate("off", null);
        }
        if (!gate.why().isEmpty()) {
            said(LEARN_CURVE, false, gate.why(), gate.left());
            said(LEARN_DELTA, false, gate.why(), gate.left());
            return;
        }

        double error = tuning.roomTarget - indoorSlow;
        if (tuning.learnSunTerm) {
            error -= state.sunTerm.correction(demand, held);
        }

        Gate lightGate = tuning.learnSunTerm
                ? evidenceGate(inputs, dt, demand, indoorSlow, flowSetpoint, position)
                : new Gate("", null);

        if (!tableSteers()) {
            learnOffsetAndSlope(demand, error, dt);
            learnFromSaturatedOffset(error, dt);
            said(LEARN_CURVE, true, lightGate.why().isEmpty() ? "" : "sun_off", state.learnHours);
        } else {
            said(LEARN_CURVE, false, "table_steers", null);
        }

        state.learnHours += dt / 3600.0;

        if (!lightGate.why().isEmpty()) {
            said(LEARN_DELTA, false, lightGate.why(), lightGate.left());
        } else {
            calibrateExpectedDelta(inputs, demand, indoorSlow, dt);
        }
    }                   // _learn

    void calibrateExpectedDelta(ControlInputs inputs, double demand, double indoorSlow, double dt) {

        Double read = state.deltaFilter.value();
        double weight = inputs.flow != null ? deltaWeight(inputs.flow, indoorSlow) : 0.0;
        if (inputs.ret == null) {
            said(LEARN_DELTA, false, "no_return", null);
        } else if (read == null || state.secondsSettled < tuning.deltaSettleSeconds) {
            said(LEARN_DELTA, false, "not_settled", null);
        } else if (Math.abs(indoorSlow - tuning.roomTarget) > tuning.deltaColdGuard) {
            said(LEARN_DELTA, false, "off_target_delta", null);
        } else if (weight <= 0.0) {
            said(LEARN_DELTA, false, "lukewarm", null);
        } else {
            double scale = clamp(
                    read / (tuning.deltaDesign * Math.min(1.2, demand)),
                    tuning.deltaScaleMin,
                    tuning.deltaScaleMax
            );

            state.deltaScale.update(scale, dt * weight);
            said(LEARN_DELTA, true, "", state.deltaScale.value());
        }

    }                   // _calibrate_expected_delta

    Rules tableRules() {
        return new Rules(
                tuning.tableRedHours,
                tuning.tableGreenHours,
                tuning.tableGreenSpread,
                3,
                1
        );
    }                   // table_rules

    List<Bin> tableBins() {
        return points.bins(tableRules());
    }                   // table_bins

    void collectPoint(ControlInputs inputs, double dt, double demand, Double indoor, Double indoorSlow,
                      double flowSetpoint, double position, ControlOutput output) {

        Double outdoor = state.outdoor.value();
        Gate gate = evidenceGate(inputs, dt, demand, indoorSlow, flowSetpoint, position);
        String why = gate.why();
        if (why.isBlank()) {
            if (indoor == null || outdoor == null) {
                why = indoor == null ? "no_indoor" : "no_outdoor";
            } else if (Math.abs(indoorSlow - tuning.roomTarget) > tuning.tableIndoorBand) {
                why = "off_target";
            } else if (Math.abs(indoor - indoorSlow) > tuning.tableIndoorTrend) {
                why = "indoor_drift";
            } else if (Math.abs(inputs.outdoor - outdoor) > tuning.tableOutdoorTrend) {
                why = "outdoor_drift";
            }
        }

        if (!why.isBlank()) {
            state.secondsSteady = 0.0;
            said(LEARN_TABLE, false, why, gate.left());
            return;
        }

        state.secondsSteady += dt;
        if (state.secondsSteady < tuning.tableSteadySeconds) {
            said(LEARN_TABLE, false, "settling", tuning.tableSteadySeconds - state.secondsSteady);
            return;
        }

        double room = tuning.roomTarget;
        double sensitivity = Curve.indoorSensitivity(
                outdoor,
                room,
                tuning.designOutdoor,
                effectiveSlope(),
                curvature(),
                balance()
        );

        double need = inputs.flow + sensitivity * (room - indoorSlow) - room;
        points.add(outdoor, need, inputs.wind, inputs.hour, dt / 3600);
        out.flags.add("table_point");
        said(LEARN_TABLE, true, "", points.hoursAt(outdoor, inputs.hour));

    }                   // _collect_point

    void refreshTableFit(double dt) {
        sinceFit += dt;
        if (sinceFit < tuning.tableFitSeconds) {
            return;
        }

        sinceFit = 0.0;
        double room = tuning.roomTarget;

        String distrust = distrust();
        houseBalance = !distrust.isBlank() ? null : house.balance(room);
        houseNightBalance = !distrust.isBlank() ? null : house.nightBalance(room);
        double fitBalance = balance();
        if (houseBalanceSteers()) {
            fitBalance = clamp(
                    houseNightBalance.outdoor(),
                    room + tuning.balanceShiftMin,
                    room + tuning.balanceShiftMax
            );
        }

        CurveFit fit = Fitting.fitCurve(
                tableBins(),
                room,
                tuning.designOutdoor,
                fitBalance,
                tuning.curveSlope,
                tuning.curveCurvature,
                tuning.curveBendLimit,
                Fitting.DEFAULT_PRIOR_WEIGHT,
                tuning.tableMaxGreenGap
        );

        tableFit = fit.used() > 0 ? fit : null;


    }                   // _refresh_table_fit

    boolean houseBalanceSteers() {
        return (
                tuning.tableBalanceFromHouse
                        && houseNightBalance != null
                        && houseNightBalance.error() <= tuning.tableBalanceTrust
        );
    }                   // _house_balance_steers

    void steerTowardTable(double dt) {

        CurveFit fit = tableFit;
        if (fit == null || !tableSteers() || dt <= 0.0) {
            return;
        }

        double days = dt / 86400;
        double room = tuning.roomTarget;
        double design = tuning.designOutdoor;

        double number = Curve.evrNumber(effectiveSlope(), room, design);
        double goal = Curve.evrNumber(fit.slope(), room, design);
        number = toward(number, goal, tuning.tableNumberPerDay * days);
        state.slopeTrim = clamp(
                Curve.evrSlope(number, room, design) - tuning.curveSlope,
                tuning.slopeMin - tuning.curveSlope,
                tuning.slopeMax - tuning.curveSlope
        );

        if (houseBalanceSteers()) {
            double shift = clamp(
                    houseNightBalance.outdoor() - room,
                    tuning.balanceShiftMin,
                    tuning.balanceShiftMax
            );
            state.balanceShift = toward(
                    state.balanceShift,
                    shift,
                    tuning.tableBalancePerDay * days
            );
        }
        if (tuning.curveBendLimit <= 0.0) {
            state.bend = null;
        } else if (state.bend != null || fit.curvature() != tuning.curveCurvature) {
            state.bend = toward(curvature(), fit.curvature(), tuning.tableBendPerDay * days);
        }

    }                   // _steer_toward_table

    void learnGain(ControlInputs inputs, double dt, double flowSetpoint, Double position) {

        if (dt <= 0.0 || inputs.flow == null) {
            said(LEARN_GAIN, false, "no_flow", null);
            return;
        }
        if (Math.abs(flowSetpoint - inputs.flow) > 1.0) {
            said(LEARN_GAIN, false, "flow_off", null);
            return;
        }
        if (inputs.boilerFailing) {
            said(LEARN_GAIN, false, "boiler_failing", null);
            return;
        }
        if (inputs.sweeping || state.secondsSinceSweep < tuning.learnAfterOverrideSeconds) {
            said(
                    LEARN_GAIN,
                    false,
                    inputs.sweeping ? "sweeping" : "after_sweep",
                    inputs.sweeping ? null : tuning.learnAfterOverrideSeconds - state.secondsSinceSweep
            );
            return;
        }

        if (state.secondsSinceOff < tuning.learnAfterOverrideSeconds) {
            if ("off".equals(state.coldAfter)) {
                said(LEARN_GAIN, false, COLD_WHY.get(state.coldAfter), null);
            } else {
                said(LEARN_GAIN, false, "after_off", tuning.learnAfterOverrideSeconds - state.secondsSinceOff);
            }
            return;
        }

        Double measured = inputs.position != null ? inputs.position : position;
        if (measured == null) {
            said(LEARN_GAIN, false, "no_position", null);
            return;
        }

        if (inputs.boiler != null && inputs.ret != null) {
            double lift = inputs.boiler - inputs.ret;
            if (lift < valveMap.getMinLift()) {
                said(LEARN_GAIN, false, "low_lift", null);
                return;
            }
            Double mapped = valveMap.gainAt(measured, lift);
            if (mapped == null) {
                said(LEARN_GAIN, false, "map_unknown", null);
                return;
            }
            said(LEARN_GAIN, true, "", state.processGain);
            double share = 1.0 - Math.exp(-dt / tuning.gainHorizonSeconds);
            state.processGain += (clamp(mapped, 0.05, 2.0) - state.processGain) * share;
            return;
        }

        said(LEARN_GAIN, true, "", state.processGain);
        state.gainFit.add(measured, inputs.flow, dt);
        Fit fit = state.gainFit.fit(tuning.gainMinVariance);
        if (fit.identifiable() && 0.05 <= fit.slope() && fit.slope() <= 2.0) {
            state.processGain = fit.slope();
        }
    }                   // _learn_gain

    public ControlOutput step(ControlInputs inputs) {
        out = new ControlOutput();
        double dt = Math.clamp(inputs.dt, 0.0, 24.0 * 3600.0);
        double controlDt = Math.min(dt, 4.0 * tuning.cycleSeconds);

        Outdoors outdoors = outdoor(inputs, dt, out);
        Indoors indoors = indoor(inputs, dt, out);
        timers(inputs, dt, out);

        state.levelFit.fade(dt);

        double demandTemp = Math.max(0.0, tuning.roomTarget - outdoors.filtered());
        double demand = demandTemp / tuning.designSpan();

        double curveOutdoor = curveOutdoor(inputs.outdoor, outdoors.filtered());
        CurvePoint curvePoint = curve(curveOutdoor);

        double roomTrim = 0.0;

        if (indoors.fused() != null) {
            double gain = tuning.roomGain;
            if (state.recovering && indoors.fused() < tuning.roomTarget) {
                double band = tuning.coastComfortBand;
                double share = band <= 0.0 ? 1.0 : clamp((tuning.roomTarget - indoors.fused()) / band, 0.0, 1.0);
                gain *= 1.0 + (tuning.coastRecoveryGain - 1.0) * share;
            }
            roomTrim = clamp(
                    gain * (tuning.roomTarget - indoors.fused()),
                    -tuning.roomErrorLimit,
                    tuning.roomErrorLimit
            );
        }

        double overrideTrim = inputs.overrideActive ? -tuning.overrideLowering : 0.0;
        Delta delta = delta(
                inputs,
                indoors.fused(),
                demand,
                out,
                dt,
                curvePoint.flow() + roomTrim + overrideTrim,
                indoors.slow()
        );

        double flowSetpoint = tuning.clampFlow(curvePoint.flow() + roomTrim + overrideTrim + delta.trim());

        observeHouse(inputs, indoors.fused(), delta.delta(), dt);
        String emergency = EMERGENCY_KINDS.contains(inputs.emergency) ? inputs.emergency : "";
        String mode;
        if (!emergency.isBlank()) {
            mode = MODE_EMERGENCY;
            state.coasting = false;
            if (EMERGENCY_FLOW.equals(emergency)) {
                flowSetpoint = tuning.clampFlow(tuning.emergencyFlow);
            }
        } else {
            mode = mode(inputs, outdoors.summer(), indoors.fused());
            mode = coast(inputs, indoors.fused(), mode, out);
        }

        watchRadiators(mode, indoors.fused(), delta.delta(), delta.expected(), dt, out, inputs.sweeping);
        if (MODE_COAST.equals(mode)) {
            state.secondsSinceCoast = 0.0;
            state.secondsLearningHold = 0.0;
            state.learningHoldCell = null;
            state.recovering = true;
        } else if (!MODE_HEATING.equals(mode) || (indoors.fused() != null && indoors.fused() >= tuning.roomTarget)) {
            state.recovering = false;
        }

        if (MODE_WARM.equals(mode)) {
            state.secondsWarm += dt;
        } else if (MODE_HEATING.equals(mode)) {
            state.secondsWarm = Math.max(
                    0.0,
                    state.secondsWarm - dt * tuning.learnWarmTrapDecay
            );
        }

        out.boilerOverheated = boilerOverheated(inputs.boiler);
        boolean heatSource = heatSource(mode, dt, inputs.hotWater, out, inputs.sweeping);
        String innerMode = innerMode(inputs, mode, emergency);
        Double cap = MODE_HEATING.equals(innerMode) ? coldBoilerCap(inputs) : null;
        Inner inner = innerLoop(
                inputs,
                innerMode,
                flowSetpoint,
                controlDt,
                cap
        );
        out.coldBoilerCap = cap;
        if (cap != null && inner.position() >= cap - 0.01) {
            out.flags.add("cold_boiler");
        }

        if (!MODE_HEATING.equals(mode)) {
            String why = inputs.sweeping ? "sweeping" : String.format("mode:%s", mode);
            List<String> keys = List.of(LEARN_CURVE, LEARN_SUN, LEARN_TABLE, LEARN_DELTA, LEARN_GAIN);

            for (String key : keys) {
                said(key, false, why, null);
            }
        }

        if (MODE_HEATING.equals(mode)) {
            learn(
                    inputs,
                    dt,
                    demand,
                    indoors.slow(),
                    flowSetpoint,
                    inner.position()
            );

            learnGain(inputs, dt, flowSetpoint, inner.position());
            collectPoint(
                    inputs,
                    dt,
                    demand,
                    indoors.fused(),
                    indoors.slow(),
                    flowSetpoint,
                    inner.position(),
                    out
            );
        } else {
            state.secondsSteady = 0.0;
        }
        points.fade(dt / 3600.0, tuning.tableHalfLifeDays * 24.0);
        refreshTableFit(dt);
        steerTowardTable(dt);

        shadowValveMap(inputs, mode, flowSetpoint, dt, out);

        Double command = command(inner.position(), inputs.position, dt, out);

        out.position = state.position;
        out.commandPosition = command;

        out.flowSetpoint = (MODES_STOPPED.contains(mode) || EMERGENCY_VALVE.equals(emergency) ? null : flowSetpoint);
        state.lastFlowSetpoint = out.flowSetpoint;
        out.failsafeFlow = (out.flowSetpoint != null ? out.flowSetpoint : tuning.clampFlow(curvePoint.flow()));

        coldUntilTarget(mode, inputs, indoors.fused(), indoors.slow(), dt, out);
        if (MODES_STOPPED.contains(mode)) {
            state.secondsSinceStop = 0.0;
        } else {
            state.secondsSinceStop += dt;
        }
        out.flowError = inner.error();
        out.curveFlow = curvePoint.flow();
        out.roomTrim = roomTrim;
        out.overrideTrim = overrideTrim;
        out.deltaTrim = delta.trim();
        out.indoorFused = indoors.fused();
        out.indoorSlow = indoors.slow();
        out.outdoorFiltered = outdoors.filtered();
        out.curveOutdoor = curveOutdoor;
        out.outdoorSummer = outdoors.summer();
        out.delta = delta.delta();
        out.deltaExpected = delta.expected();
        out.demand = demand;
        out.effectiveSlope = curvePoint.slope();
        out.effectiveKp = inner.kp();
        out.mode = mode;
        if (inputs.sweeping) {
            out.reason = SWEEP_REASON;
        } else if (!emergency.isBlank()) {
            out.reason = emergencyReason(emergency, tuning.emergencyPosition, tuning.clampFlow(tuning.emergencyFlow));
        } else {
            out.reason = MODE_REASONS.getOrDefault(mode, "");
        }
        out.heatSource = heatSource;

        return out;
    }                   // step

    public void restoreRuntime(Map<String, ?> runtime) {
        if (runtime.get("starved") instanceof Boolean starved) {
            this.starved = starved;
        }

        burnerLeadSeconds(Parsing.asOptionalFloat(runtime.get("burner_lead")));
    }                   // starved och burner_lead, som inte ligger i LearnedState; det som saknas ändrar ingenting
}
