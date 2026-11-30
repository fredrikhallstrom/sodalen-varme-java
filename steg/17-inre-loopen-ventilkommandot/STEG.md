# Steg 17: Inre loopen och ventilkommandot

> **Originalet:** [`controller.py`](controller.py) i den här mappen, raderna
> `_shadow_valve_map` (806–837) och `_feed_forward` till och med `_command`
> (1298–1545). Det här är den snabba slingan: felet i tilloppet blir ett
> ventilläge, och ventilläget blir ett kommando till Shellyn, eller inget.

`step()` anropar det så här (raderna 272, 349–353, 384 och 386):

```python
control_dt = min(dt, 4.0 * tuning.cycle_seconds)
...
inner_mode = self._inner_mode(inputs, mode, emergency)
cap = self._cold_boiler_cap(inputs) if inner_mode == MODE_HEATING else None
target, flow_error, effective_kp = self._inner_loop(
    inputs, inner_mode, flow_setpoint, control_dt, cap=cap
)
...
self._shadow_valve_map(inputs, mode, flow_setpoint, dt, out)
command = self._command(target, inputs.position, dt, out)
```

Sju delar:

- **`innerMode`:** läget den inre slingan kör i. Sig självt, utom i
  nödkörning med fast tillopp: då är det en vanlig slinga på det börvärdet
  (`heating`), och utan tilloppsgivare `hold` tills `failsafeAfterSeconds`
  gått, sedan `failsafe`. Nödkörning med fast ventil förblir `emergency`.
- **`valveGain`:** K tillopp per procent slag där ventilen står. Kartan
  svarar när `valveMapGain` är på och den har panna och retur; annars den
  lärda `processGain`. Läget är det slingan senast *bad om*, inte det
  Shellyn rapporterar: efter ett stopp står rapporten kvar på stängt medan
  ventilen är på väg.
- **`resumePosition`:** var slingan startar när den inte har någon integral
  att lita på. I drift det rapporterade läget. Efter ett stopp först
  kartan, sedan förstärkningen (`(börvärde − retur) / processGain`, högst
  `resumePositionMax`), sedan rapporten ändå, sist noll.
- **`feedForward`:** flyttar integralen med ändringen i kartans svar sedan
  förra cykeln, gånger `valveFeedforwardGain` och högst
  `valveFeedforwardStep` åt något håll. Utan svar händer ingenting, och
  nästa svar börjar om i stället för att kliva över luckan.
- **`innerLoop`:** ventilläget den här cykeln, felet och det Kp som gällde.
  Stoppade lägen ger noll, `failsafe` och `emergency` fasta lägen, `hold`
  det förra kommandot. I reglering: Kp skalas om efter ventilens
  förstärkning och får stiga långsamt, en återstart sätter startläget och
  väntan på vattnet, väntan lämnar över utan hopp, framkopplingen, sedan
  PID:en. `cap` är det mesta ventilen får öppna när pannskyddet säger så:
  slingan mättar på det som på ett ändläge.
- **`shadowValveMap`:** lär kartan varje cykel, säger `LEARN_VALVE_MAP`
  med `no_data` när något saknas, frågar kartan bara i `heating` och
  poängsätter svaret bara när ventilen stått still och tilloppet ligger
  inom en halv grad från börvärdet.
- **`command`:** läget att skicka, eller null för att lämna ventilen. Målet
  avrundas till heltal; små steg mot förra kommandot skickas inte, utom
  till ändlägena. En ventil som rapporterar långt från det den sändes, så
  länge att den inte kan vara på väg, sänds dit igen med flaggan
  `valve_adrift`.

## Testerna väntar sig

Skalet ligger sist i `HeatingController`. En ny post, `Inner`, för Pythons
tupel. Inga nya fält: allt tillstånd finns redan i `LearnedState`.

```java
public record Inner(double position, Double error, double kp) {}

public class HeatingController {
    void shadowValveMap(ControlInputs inputs, String mode, double flowSetpoint, double dt, ControlOutput out)  // _shadow_valve_map
    void feedForward(ControlInputs inputs, double flowSetpoint)                                                  // _feed_forward
    String innerMode(ControlInputs inputs, String mode, String emergency)                                        // _inner_mode
    Inner innerLoop(ControlInputs inputs, String mode, double flowSetpoint, double controlDt)                    // cap = None
    Inner innerLoop(ControlInputs inputs, String mode, double flowSetpoint, double controlDt, Double cap)        // _inner_loop
    double valveGain(ControlInputs inputs)                                                                       // _valve_gain
    double resumePosition(ControlInputs inputs, double flowSetpoint)                                             // _resume_position
    Double command(double target, Double reported, double dt, ControlOutput out)                                // _command
}
```

Där Python och Java skiljer sig:

- **`float(round(_clamp(target, 0.0, 100.0)))`** i `_command`: Pythons
  `round` avrundar halvor till jämnt, så 22,5 blir `22` och 23,5 blir
  `24`. Javas `Math.round` avrundar halvor uppåt och ger `23`. Rätt är
  `Math.rint(clamp(target, 0.0, 100.0))`. Facit har gott om halvor.
- **`pid_step(..., out_max=top)`** är `Pid.step(setpoint, measurement,
  lastMeasurement, integral, dt, new PidGains(kp, ti, td, deadband, 0.0,
  top))`: Pythons `out_min` har standardvärdet 0. Svaret är en
  `PidResult` med `output()`, `integral()` och `error()`.
- **`bumpless_integral(position=x)`** är `Pid.bumplessIntegral(x)`.
- **Importerna:** `Pid`, `PidGains` och `PidResult` ligger i
  `se.sodalen.heating.pid` och finns inte i `HeatingController` än.
- **`_rising_slowly`** och **`_deadbanded`** finns sedan steg 12 som
  `risingSlowly(Double last, double wanted, double dt, double seconds)` och
  `deadbanded(double, double)`.
- **`None in (inputs.position, inputs.flow, inputs.ret, inputs.boiler)`**
  är fyra `== null` med `||` emellan.
- **`wanted != state.position`:** `wanted` är en `double`, så jämförelsen
  unboxar och jämför tal. Skriv aldrig `Double != Double`: det jämför
  referenser och svarar fel för lika tal.
- **`held = state.position` / `if held is None`:** `state.position` är en
  `Double`, null tills det första kommandot gått.
- **`state.last_flow = inputs.flow`** kopierar en `Double` som kan vara
  null; efter `flow = float(inputs.flow)` är `flow` ett tal.
- **`mode in MODES_STOPPED`** är `MODES_STOPPED.contains(mode)`, och
  `mode == MODE_X` är `MODE_X.equals(mode)`. Lägena ur facit är nya
  strängar.
- **`self._said(...)`** är `said(...)` och skriver i regulatorns fält
  `out`, inte i parametern. Testerna sätter `loop.out = out` före anropet.
- **`self.tuning.valve_map_gain`** är en `boolean`, `tuning.valveMapGain`.
- **`position = state.position if ... else inputs.position`** kan bli
  null; `valveMap.gainAt(Double, Double)` tål det och svarar null.
- **Tupeln** `return 0.0, None, 0.0` är `new Inner(0.0, null, 0.0)`.

## Ordning

1. `innerMode` (`InnerLoopTest.TheInnerMode`): bara nödkörningen bryts ner.
2. `valveGain` (`TheValveGain`): kartan eller förstärkningen.
3. `resumePosition` (`TheResumePosition`): fem utgångar i ordning.
4. `feedForward` (`TheFeedForward`): ett klampat steg på integralen.
5. `shadowValveMap` (`TheShadowValveMap`): lär, säg, fråga, poängsätt.
6. `innerLoop` (`TheInnerLoop`): den långa; anropar de tre ovanför.
7. `command` (`TheCommand`): avrundningen, dödbandet, driften.
8. `SameAsPython`: nio facitfiler, 2 993 fall. Kartorna i `valve_maps.csv` är recept
   som spelas upp på nytt för varje rad, för `observe` och `score` ändrar
   kartan.

## Klurigt

- **`_inner_mode` svarar `mode` oförändrat** när läget inte är
  `emergency` *eller* nödkörningen är `valve`. Bara `flow`-nödkörning
  bryts ner: utan tillopp `hold` eller `failsafe` efter
  `failsafeAfterSeconds` (`>=`), med tillopp `heating`.
- **`_inner_loop` har fyra fasta utgångar före regleringen,** och de
  städar olika: stoppade lägen och `emergency` sparar `inputs.flow` i
  `last_flow`, `failsafe` och `hold` nollar det. Stoppade lägen och
  `failsafe` nollar `last_feedforward`, `emergency` gör det inte. `hold`
  rör inte integralen och sätter `needs_reseed` bara när givaren varit
  borta `reseedAfterSeconds` (`>=`).
- **`top`** är 100 utan `cap`, annars `cap` klampat till 0–100.
- **Kp i tre steg:** `wanted_kp` från förstärkningen (klampad kvot mellan
  `gainScaleMin` och `gainScaleMax`, förstärkningen minst 0,05), `last_kp`
  nollas vid återstart (`needs_reseed` eller `position` null), sedan
  `risingSlowly`. Det *effektiva* Kp sparas och returneras, också när
  cykeln slutar i väntan på vattnet.
- **Återstarten** sätter `resume_position` till `min(top, _resume_position)`,
  `resume_hold_left` till `resumeHoldSeconds`, integralen bumpless på
  startläget, `needs_reseed` falskt och `last_flow` till det här tilloppet.
  Observera att `_resume_position` frågas *medan* `needs_reseed` ännu är
  sant, så den tar inte rapporten först då; är det bara `position` som
  är null tar den rapporten direkt.
- **Väntan på vattnet** gäller när `resume_hold_left > 0` och
  `resume_position` finns: tiden räknas ner först, och om tilloppet
  fortfarande är under börvärdet *och* tid är kvar står ventilen på
  `min(top, resume_position)` med felet `börvärde − tillopp` och
  `last_feedforward` nollat. Annars lämnas över: `resume_hold_left` 0 och
  integralen `resume_position − kp · deadbanded(fel)`, klampad ±100.
- **`_feed_forward` kallas före PID:en varje reglerande cykel,** också
  den första efter överlämningen. Med `gain <= 0` är `mapped` None, så
  `last_feedforward` blir null.
- **`_valve_gain`** använder `state.position` före `inputs.position`, och
  lyftet är `boiler − ret`. Kartan frågas bara med `valveMapGain` på och
  båda temperaturerna; svarar den null gäller `processGain`.
- **`_resume_position` i ordning:** rapporten utan `needs_reseed`; kartan;
  förstärkningen när `ret` finns och `processGain > 0.05`, klampad till
  0–`resumePositionMax`; rapporten även med `needs_reseed`; 0.
- **`_shadow_valve_map` observerar först, säger sedan,** och går hem före
  frågan i alla lägen utom `heating`. Poängen kräver `settled()`,
  tillopp, och `|flow − börvärde| <= 0.5`: en halv grad exakt räknas.
- **Två `_inner_loop` i rad utan `_command` emellan** reglerar inte: `state.position`
  är kvar på null, så varje cykel är en återstart, och den andra tar
  rapporten (0) som startläge eftersom `needs_reseed` nu är falskt. Så
  gör Python också; `step()` kallar alltid `_command` efter.
- **`_command` utan tidigare läge** sätter det, nollar driftklockan och
  skickar, utan att fråga om drift. Sedan: driftklockan nollas när rapporten saknas eller
  ligger inom `positionDriftLimit` (`<`), annars räknas `dt` på. `moved`
  är steget `>= minPositionStep`, eller ett ändläge som skiljer sig alls.
  `adrift` (`>=` `positionDriftSeconds`) flaggas *innan* beslutet, så
  flaggan kommer också när `moved` är sant samtidigt. Skickas något nollas
  klockan.

## Nytt i originalet medan steget pågår

- **2026-11-30, elpatron vid driftstopp.** När brännaren stannat tar
  elpatronen över som värmekälla, och pannskyddet räknar från elpatronens
  maxtemperatur i stället för brännarens larmgräns. Ny modul
  [`standin.py`](standin.py), och [`texts.py`](texts.py) har fått
  `STANDIN_NAMES`, `standin_text` och `standin_status_text`. Båda ligger i
  den här mappen.
- **Regulatorn är orörd.** `controller.py` och `model.py` ändrades inte, så
  `_cold_boiler_cap`, `_inner_loop` och resten räknar som förut och inga
  facitfiler har ändrats. Det nya sitter i lagret utanför: det bestämmer
  vad som kommer in i `ControlInputs.boilerLimit` och `boilerFailing`.
  Stegets tester kräver därför inget av det.
