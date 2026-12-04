# Steg 18: Regulatorn – inlärningen och dess grindar

> **Originalet:** [`controller.py`](controller.py) i den här mappen, `_learn`
> till och med `_learn_from_saturated_offset` (1547–2013), samt
> `table_status` och `table_steers` (2134–2150). Inlärningen flyttar kurvan
> efter husets kvarvarande rumskorrigering, men bara när mätningen säger
> något om kurvan.

`step()` anropar delarna så här (raderna 365–373 och 407):

```python
if mode == MODE_HEATING:
    self._learn(inputs=inputs, dt=dt, demand=demand,
                indoor_slow=indoor_slow, flow_setpoint=flow_setpoint,
                position=target)
    self._learn_gain(...)
    self._collect_point(...)
...
self._cold_until_target(mode, inputs, indoor, indoor_slow, dt, out)
```

I det här steget anropas metoderna direkt i testerna. `step()`-ordningen
testas i steg 20.

Elva delar:

- **`fellShort`:** värmekällan räcker inte när ventilen redan är vid sitt
  öppna stopp – eller vid pannskyddets lägre `cap` – och tilloppet ligger
  mer än `learnMaxFlowError` under börvärdet. Överensstämmer inte läget
  eller saknas tillopp/börvärde är det inte ett kortfall.
- **`warming`:** huset stiger minst `learnTargetWarming` grader per timme,
  räknat mellan snabba och långsamma innetemperaturmedelvärden.
- **`coldUntilTarget`:** efter sotning, sparläge, kortfall eller avstängt
  värmeläge håller den orsakens klocka på noll medan huset är kallt. När
  huset når målet, eller väntan är slut och det inte längre värms, släpper
  den orsaken.
- **`evidenceGate`:** svarar med den första stängda grinden och sekunder
  kvar om det är en väntan. `Gate("", null)` betyder att alla är öppna.
- **`evidenceGatesOpen`:** samma grindar utan inlärningens av/på-knapp.
- **`mayLearn`:** grindarna plus `learnEnabled`.
- **`raiseCurveAt`:** delar en tilloppskorrigering vid en viss utetemperatur
  mellan balanspunkten och lutningen, efter hur mycket varje del kan flytta
  kurvan där.
- **`learnOffsetAndSlope`:** lägger till felet i två regressioner. Nivån
  följer det senaste medelfelet; lutningen ändras först när vädret varierat
  tillräckligt för att regressionen ska kunna identifiera den. Sedan
  roteras kurvan kring medelvädret.
- **`learnFromSaturatedOffset`:** när balansen stått i sitt nedre stopp
  medan huset värmestoppar tillräckligt länge, ger lutningen en enda
  tidsvägd knuff och klockan börjar om.
- **`tableStatus` och `tableSteers`:** svarar i ordningen avstängd tabell,
  inlärning av, ingen anpassning, kedjan kan inte styra, tabellen styr.
- **`learn`:** samordnar soltermen, grindarna och kurvlärarna. Timmar räknas
  också när tabellen styr; den avslutar till sist med den tomma
  `calibrateExpectedDelta`-stubben från steg 19.

## Testerna väntar sig

Skalet ligger sist i `HeatingController`. En ny post bär Pythons
`(why, left)`:

```java
public record Gate(String why, Double left) {}

public class HeatingController {
    boolean fellShort(String mode, ControlInputs inputs, Double flowSetpoint)             // cap = None
    boolean fellShort(String mode, ControlInputs inputs, Double flowSetpoint, Double cap) // _fell_short
    boolean warming(Double indoor, Double indoorSlow)                                    // _warming
    void coldUntilTarget(String mode, ControlInputs inputs, Double indoor, Double indoorSlow,
                         double dt, ControlOutput out)                                    // _cold_until_target
    Gate evidenceGate(ControlInputs inputs, double dt, double demand, Double indoorSlow,
                      double flowSetpoint, double position)                               // sun_rule = LIGHT
    Gate evidenceGate(ControlInputs inputs, double dt, double demand, Double indoorSlow,
                      double flowSetpoint, double position, String sunRule)               // _evidence_gate
    boolean evidenceGatesOpen(ControlInputs inputs, double dt, double demand, Double indoorSlow,
                              double flowSetpoint, double position)                       // _evidence_gates_open
    boolean mayLearn(ControlInputs inputs, double dt, double demand, Double indoorSlow,
                     double flowSetpoint, double position)                                // _may_learn
    void raiseCurveAt(double outdoor, double supply, boolean slopeToo)                    // _raise_curve_at
    void learnOffsetAndSlope(double demand, double error, double dt)                      // _learn_offset_and_slope
    void learnFromSaturatedOffset(double error, double dt)                               // _learn_from_saturated_offset
    public String tableStatus()                                                          // table_status
    public boolean tableSteers()                                                         // table_steers
    void learn(ControlInputs inputs, double dt, double demand, Double indoorSlow,
               double flowSetpoint, double position)                                     // _learn
    void calibrateExpectedDelta(ControlInputs inputs, double demand, double indoorSlow,
                                double dt)                                               // steg 19
}
```

Inga nya fält behövs. Klockorna, regressionerna, soltermen och kurvans
begränsningar finns i `LearnedState` och `Tuning`. Facitfilerna innehåller
201 fall: 12 kortfall, 7 uppvärmningar, 10 kylförlopp, 30 grindar, 120
kurvdelningar, 4 regressioner, 6 mättade balanser, 5 tabellstatusar och 7
hela inlärningsbeslut.

## Där Python och Java skiljer sig

- `setattr(state, COLD_CLOCKS[cause], 0.0)` blir ett val av rätt Java-fält
  per orsak; kartans strängar är Pythons fältnamn.
- `getattr(self, "_out", None)` är Java-fältet `out`, som kan vara `null`
  när metoderna anropas utanför en cykel. Gate-testen sätter `out` när de
  behöver testa ofullständiga innegivare.
- `state.sun_heat.value or 0.0` motsvarar ett null-test på `Double`.
- `x ** 2 / room` är potensen av `x` före divisionen. Skriv ut
  `Math.pow(x, 2.0)` tydligt; samma prioriteringsfälla finns i
  `balanceFromOffset` från steg 11.
- `a <= position <= b` är två jämförelser med `&&`.
- `_, error_slope, identifiable = fit(...)` är posten `Fit`.
- `sun_rule == SUN_RULE_NONE` och de andra solreglerna ska jämföras med
  `equals`, inte Java-strängars `==`.
- Den första stängda grinden vinner. Byt inte ordning på kontrollerna;
  det är också den första orsaken som visas.

## Ordning

1. `fellShort` (`TheFellShort`): cap, lägesgräns och strikt tilloppsfel.
2. `warming` (`TheWarming`): nullvärden, nollspann och vald takt.
3. `coldUntilTarget` (`TheColdHouse`): orsakernas prioritet, klockor och
   återhämtningen.
4. `evidenceGate` (`TheEvidenceGate`): varje grind, väntan och ordning.
5. `evidenceGatesOpen` och `mayLearn` (`TheMayLearn`): av/på-knappen.
6. `raiseCurveAt` (`TheRaiseCurveAt`): korrigeringens delning och stopp.
7. `learnOffsetAndSlope` (`TheRegression`): två regressioner och rotation.
8. `learnFromSaturatedOffset` (`TheSaturatedBalance`): väntan och en knuff.
9. `tableStatus` och `tableSteers` (`TheTableStatus`): statusordningen.
10. `learn` (`TheLearn`): solterm, grind, tabell och timmar.
11. `SameAsPython`: nio facitfiler, 201 rader. `LEARN_DELTA` och
    `deltaScale` i grenen som lämnar över till steg 19 jämförs inte.

## Klurigt

- **`fellShort`:** positionen är rapporterat läge om det finns, annars
  `state.position`. Om båda saknas kan Python inte jämföra med `top`; i
  `step()` har ventilkommandot satt läget före. Facit använder därför inte
  det fallet.
- **`coldUntilTarget`:** sotning vinner över sparläge, kortfall och av.
  En ny orsak nollställer `secondsCold`; under återhämtningen hålls bara
  dess egen klocka på noll. `>= roomTarget` släpper direkt. Maxväntan
  släpper bara när `warming` också är falsk.
- **`evidenceGate`:** `secondsSinceSun <= 0.0` är en egen grind före
  väntan efter sol. En känd solterm kan öppna just solgrinden; en okänd
  term faller tillbaka till ljusgrinden. En aktiv givare utan korrigerad
  läsning stänger grinden, men en avstängd givare gör det inte.
- **`raiseCurveAt`:** ett positivt tillägg flyttar utetemperaturen till
  `balance - 1.0`, eftersom kurvan är platt ovanför balansen. Lutningens
  bidrag finns i `room` även när `slopeToo` är falskt, men lutningen får då
  inte flyttas.
- **`learnOffsetAndSlope`:** `levelFit` får alltid vikt noll för klockan;
  `curveFit` får `dt`. Lutningen ändras bara om `Fit.identifiable()` är
  sant, med `min(1.0, ...)` på återställningen, och kurvan roteras efteråt.
- **`learnFromSaturatedOffset`:** bara nedre balansstoppet och ett varmt
  hus räknas. Timmarna är `secondsOffsetSaturated / 3600.0`; efter knuffen
  nollas klockan så att den inte integrerar varje cykel.
- **`learn`:** solens fel dras av från rumfelet. `learnHours` ökar även när
  tabellen styr, men inte när en grind är stängd eller inlärningen är av.
  `sun_off` beskriver att kurvan fortsätter trots ljusgrinden. Deltats
  kalibrering hör till steg 19.
- De större scenarierna i `test_learning_status.py`, pannans fulla
  återhämtning i `test_cold_boiler.py` och tabellens insamling/anpassning i
  `test_table_learning.py` kräver `step()` eller metoder från steg 19/20.
  Här testas de fristående metoderna och ordningen i deras resultat.