---
sessionId: session-261203-204344-aek9
---

# Krav

### Läget efter Claude-sessionen

- **Antagande:** du svarade "har ändrat till equals" på frågan om vad jag ska fortsätta med, men valde både var `_learn` ska ligga och varifrån originalet hämtas. Jag läser det som att steg 18-testerna är nästa sak. Säg till om du bara ville ha kollen.
- **Din ändring är kollad.** Raderna 1032, 1040 och 1047 i `HeatingController.java` har nu `equals`. `InnerLoopTest` är grön med ändringen, 3 101 av 3 101, körd i en kopia utanför repot. Hela sviten (38 002) körde jag före din ändring, inte efter. Ändringen ligger ocommittad hos dig.
- **Originalet är hämtat från routern** till en tillfällig mapp utanför repot: `main` på `b1cee0e` (2 december). `controller.py`, `texts.py` och `standin.py` är identiska med kopiorna i `steg/17-…/`, så inget facit för steg du redan klarat bör ändras.
- **Swiftkursen (steg 22) är pausad** sedan 2 december och rörs inte.

### Mål

Steg 18, "Regulatorn: inlärningen och dess grindar", får det de tidigare stegen fick: tester, facit ur Pythonversionen, `STEG.md` och ett tomt skal i `src/main`. Du skriver allt inuti metoderna.

### Omfattning

**Med i steg 18** (ur `controller.py`, i paketet `house`):

| Python | Java | Vad |
|---|---|---|
| `_fell_short` | `fellShort` | värmekällan hänger inte med |
| `_warming` | `warming` | huset blir fortfarande varmare |
| `_cold_until_target` | `coldUntilTarget` | orsakens klocka hålls på noll tills huset är tillbaka |
| `_evidence_gate` | `evidenceGate` | första stängda grinden och tiden kvar |
| `_evidence_gates_open` | `evidenceGatesOpen` | grindarna utan av/på-knappen |
| `_may_learn` | `mayLearn` | grindarna med av/på-knappen |
| `_raise_curve_at` | `raiseCurveAt` | delar en korrigering mellan balans och lutning |
| `_learn_offset_and_slope` | `learnOffsetAndSlope` | regressionen |
| `_learn_from_saturated_offset` | `learnFromSaturatedOffset` | lutningen när balansen står i stoppet |
| `table_status`, `table_steers` | `tableStatus`, `tableSteers` | flyttade hit från steg 19, eftersom `_learn` frågar dem |
| `_learn` | `learn` | det som binder ihop alltsammans |

**Inte med:**

- `_calibrate_expected_delta`: tom stubbe i skalet, skrivs i steg 19.
- `_learn_gain`, `_collect_point`, `_refresh_table_fit`, `_steer_toward_table`: steg 19.
- `step()` och rumskorrigeringen: steg 20.
- All logik under `src/main`: den är din.
- `steg=17` i `gradle.properties`: din att höja.
- Push: jag committar bara lokalt.

### Krav

1. Testerna ligger i `steg/18-inlarningen-grindarna/java/se/sodalen/heating/house/`, med svenska visningsnamn där du läser dem.
2. Jämförelsen med facit är en `@Nested`-klass `SameAsPython` med `@Tag("python")`, så `./gradlew utanPython` hoppar över den.
3. Facit räknas med `python3 verktyg/facit.py <heating/>` mot routerns `main`, med samma frö som förut. De äldre stegens facitfiler ska bli oförändrade, byte för byte.
4. Testerna är gröna mot en egen referenslösning som ligger utanför repot och aldrig committas eller visas om du inte ber om det.
5. Varje typiskt översättningsfel i referensen gör minst ett test rött.
6. Mot det tomma skalet kompilerar testerna och blir röda med begripliga meddelanden, inte en vägg av `NullPointerException`.
7. Testerna för `learn` håller sig gröna när du skriver `calibrateExpectedDelta` i steg 19: de säger ingenting om `LEARN_DELTA` eller `deltaScale` i grenen där `_learn` lämnar över dit.
8. `STEG.md` följer mallen från steg 17: originalets rader, delarna, vad testerna väntar sig, där Python och Java skiljer sig, ordning och klurigt.
9. `README.md` får "tester klara" på rad 18 och en mening om att `table_status` och `table_steers` flyttade från steg 19.

# Teknisk design

### Nuläge

- **Originalet:** `steg/17-inre-loopen-ventilkommandot/controller.py` är samma fil som routerns `main` har i dag. Steg 18:s metoder står på raderna 1547–2013 (`_learn` till och med `_learn_from_saturated_offset`) och 2134–2150 (`table_status`, `table_steers`). `step()` anropar dem på raderna 365–373 (`_learn`) och 407 (`_cold_until_target`).
- **Allt steget läser finns redan i Java.** Jag har kontrollerat de 25 tuningfälten (`learnTargetWaitMaxSeconds` till `tableLearning`), tillståndet i `LearnedState` (`coldAfter`, `secondsCold`, `secondsOffsetSaturated`, `secondsWarm`, `learnHours`, `curveFit`, `levelFit`, `sunTerm`, `sunHeat`), konstanterna `COLD_CLOCKS`, `COLD_WHY` och `SUN_RULE_*` i `HeatingController`, `TABLE_*` i `Model`, fältet `tableFit` och `CurveFit.steerable()`, samt `out.indoorReadings`, `out.flowSetpoint` och `out.coldBoilerCap`. Steget kräver alltså inga nya fält.
- **Mallen** är steg 17: `InnerLoopTest` med hjälpare överst, en `@Nested`-klass per metod, `SameAsPython` sist med `@CsvFileSource` (`;` som avgränsare, tom cell är null), och `Stored` för typade värden. I `verktyg/facit.py` har varje steg en funktion (`inner_loop_and_command` på rad 3386) med grenräknarna `branch` och `show`.

### Beslut

| Beslut | Val | Varför |
|---|---|---|
| Var `_learn` ligger | Steg 18, med `tableStatus` och `tableSteers` | Ditt val. De två är korta och behöver inget ur steg 19. |
| `_calibrate_expected_delta` | Tom stubbe med kommentaren "steg 19" | `learn` kompilerar och kan testas utan den. |
| Facit för `_learn` | Python kör hela `_learn`, men raderna utelämnar `LEARN_DELTA` och `delta_scale` där deltat kalibreras | Anropet står sist i `_learn`, så inget annat påverkas, och testerna tål steg 19. |
| Tupeln ur `_evidence_gate` | Ny post `Gate(String why, Double left)` | Samma mönster som `Inner`, `Delta` och `CurvePoint`. Namnet är ledigt i `house`. |
| Testklassens namn | `LearningTest` | En klass per steg, som `InnerLoopTest` och `RolloutTest`. |
| Källa för facit | Klonen från routern, `origin/main` | Ditt val. Det är grenen huset kör. |
| Skalet | Läggs i arbetskopian och committas inte | Som i steg 5, 11 och 12. Din ocommittade `equals`-ändring ligger i samma fil och ska inte följa med i min commit. |

### Vad som ändras

- **`verktyg/facit.py`:** en ny funktion `learning_and_gates(core, rng)` anropas sist i `main()`, efter `inner_loop_and_command`, så att stegen före får samma slumptal som förut. Stegtabellen får raden `("18-inlarningen-grindarna", "controller")`. Grenräknare ser till att varje grindkod och varje utgång ur `_learn` finns med i facit.
- **Tillståndet i facitraderna:** klockorna som kolumner, och `Regression` och `SunTerm` i det typade formatet som `Stored` läser, in genom `fromDict` från steg 11. Efterläget jämförs fält för fält.
- **Testerna** anropar metoderna en i taget, eftersom `step()` kommer i steg 20. Där ett Pythontest behöver flera cykler kör en hjälpare `cycle` den del av `step()` som steg 18 utgör, på samma sätt som `InnerLoopTest.cycle`.
- **Pythontester att översätta:** kandidaterna är `TestLearningGates`, `TestTheHousesOwnWait`, `TestTheLevelFollowsTheRecentError` och `TestTurningTheCurve` i `tests/test_controller.py`, samt `test_learning_status.py`, `test_cold_boiler.py` (`_fell_short` med `cap`) och `test_table_learning.py`. Jag har sett att de finns och rör metoderna, men inte läst dem rad för rad än. De som kräver mer av `step()` än steg 1–18 har skjuts till steg 20 och nämns i `STEG.md`.
- **`STEG.md`** tar upp det som skiljer språken åt i just det här steget:
  - `setattr(state, COLD_CLOCKS[...], 0.0)` finns inte i Java. Kartan har Pythons namn, så orsaken får välja fält.
  - `getattr(self, "_out", None)` är fältet `out`, som är null utanför en cykel.
  - `state.sun_heat.value or 0.0` är en `Double` som kan vara null.
  - `x ** 2 / room`: potensen binder hårdast, samma fälla som `balanceFromOffset` i steg 11.
  - `a <= position <= b` är två jämförelser med `&&`.
  - `_, error_slope, identifiable = fit(...)` är posten `Fit`.
  - `sun_rule == SUN_RULE_NONE` är `equals`, eftersom reglerna ur facit är nya strängar.
  - Ordningen på grindarna är själva svaret: den första stängda vinner.

### Kontrakt

```java
public record Gate(String why, Double left) {}        // ("", null) när alla grindar är öppna

// sist i HeatingController, under "// --- Steg 18: inlärningen och dess grindar ---"
boolean fellShort(String mode, ControlInputs inputs, Double flowSetpoint)               // cap = None
boolean fellShort(String mode, ControlInputs inputs, Double flowSetpoint, Double cap)   // _fell_short
boolean warming(Double indoor, Double indoorSlow)                                       // _warming
void coldUntilTarget(String mode, ControlInputs inputs, Double indoor, Double indoorSlow,
                     double dt, ControlOutput out)                                      // _cold_until_target
Gate evidenceGate(ControlInputs inputs, double dt, double demand, Double indoorSlow,
                  double flowSetpoint, double position)                                 // sun_rule = SUN_RULE_LIGHT
Gate evidenceGate(ControlInputs inputs, double dt, double demand, Double indoorSlow,
                  double flowSetpoint, double position, String sunRule)                 // _evidence_gate
boolean evidenceGatesOpen(ControlInputs inputs, double dt, double demand, Double indoorSlow,
                          double flowSetpoint, double position)                         // _evidence_gates_open
boolean mayLearn(ControlInputs inputs, double dt, double demand, Double indoorSlow,
                 double flowSetpoint, double position)                                  // _may_learn
void raiseCurveAt(double outdoor, double supply, boolean slopeToo)                      // _raise_curve_at
void learnOffsetAndSlope(double demand, double error, double dt)                        // _learn_offset_and_slope
void learnFromSaturatedOffset(double error, double dt)                                  // _learn_from_saturated_offset
public String tableStatus()                                                             // table_status
public boolean tableSteers()                                                            // table_steers
void learn(ControlInputs inputs, double dt, double demand, Double indoorSlow,
           double flowSetpoint, double position)                                        // _learn
void calibrateExpectedDelta(ControlInputs inputs, double demand, double indoorSlow,
                            double dt)                                                  // steg 19, tom till dess
```

Alla kroppar är tomma och svarar `null`, `0`, `false` eller ingenting, med `STEG.md`:s kommentar bredvid.

### Filer

```
steg/18-inlarningen-grindarna/
  STEG.md
  controller.py                                   (kopierad av facit.py)
  java/se/sodalen/heating/house/LearningTest.java
  resources/*.csv                                 (en fil per metod, plus serier över flera cykler)
verktyg/facit.py                                  (+ learning_and_gates)
README.md                                         (rad 18)
src/main/java/se/sodalen/heating/house/Gate.java            (skal, ocommittat)
src/main/java/se/sodalen/heating/house/HeatingController.java (stubbar sist, ocommittat)
```

Utanför repot, i den tillfälliga mappen: klonen av originalet, referenslösningen, mutantskriptet och kopian som testerna körs i.

### Hur metoderna hänger ihop

`learn` frågar `evidenceGate` upp till tre gånger med olika solregel, drar av soltermens del av felet, och lämnar sedan över till de två kurvlärarna om inte tabellen styr. `learnOffsetAndSlope` flyttar kurvan genom `raiseCurveAt`. `coldUntilTarget` körs sist i cykeln och sätter det `evidenceGate` läser nästa cykel.

```mermaid
graph LR
  subgraph S18[Steg 18]
    L[learn] --> G[evidenceGate]
    L --> T[tableSteers]
    L --> O[learnOffsetAndSlope]
    L --> S[learnFromSaturatedOffset]
    O --> R[raiseCurveAt]
    M[mayLearn] --> G
    C[coldUntilTarget] --> F[fellShort]
    C --> W[warming]
    C -. coldAfter .-> G
  end
  L -. tom stubbe .-> D[calibrateExpectedDelta steg 19]
```

### Risker

- **`_fell_short` utan något läge alls.** Är både `inputs.position` och `state.position` None kastar Python `TypeError`. I `step()` händer det inte, eftersom `_command` har satt läget före. Facit undviker fallet, och `STEG.md` säger varför.
- **Facit för äldre steg ändras ändå.** Originalet är oförändrat, så det ska inte hända. Händer det stannar jag, committar inte de filerna tyst, och säger vilka tester som kan bli röda och varför.
- **Likvärdiga mutanter.** Några felöversättningar ger samma svar för alla indata (steg 17 hade två). De redovisas med skälet i stället för att få ett konstlat test.
- **Skalet i en fil du redigerar.** Stubbarna läggs sist i `HeatingController.java` och rör inga befintliga rader. Har du filen öppen i IntelliJ med osparade ändringar kan den fråga om omladdning.

# Testning

### Hur det kontrolleras

Allt körs i en kopia av repot i den tillfälliga mappen (`rsync` utan `build`, `.gradle` och `.idea`), med `steg=18` satt bara där. Det krockar inte med IntelliJ, och din `gradle.properties` rörs inte.

```
JAVA_HOME=/usr/lib/jvm/java-25-temurin-jdk ./gradlew test
```

### Det som ska vara sant

| Kontroll | Väntat |
|---|---|
| Kopian med min referens i stubbarna, hela sviten | Allt grönt, steg 1–18 |
| Kopian med bara skalet, `LearningTest` | Kompilerar. Rött med tydliga meddelanden. |
| Kopian med bara skalet, steg 1–17 | Fortfarande grönt: skalet har inte rört något befintligt |
| `./gradlew utanPython` i kopian | Kör handtesterna, hoppar över `SameAsPython` |
| `facit.py` körd två gånger | Samma filer båda gångerna |
| `git status` efter `facit.py` | Bara `steg/18-…/` är nytt. Inga ändrade filer i `steg/01` till `steg/17`. |
| Grenräknarna i `learning_and_gates` | Varje grindkod, varje orsak i `COLD_WHY`, alla fem svar ur `table_status` och varje utgång ur `_learn` finns i facit |

### Felöversättningar som ska ge rött

Referensen bryts på ett ställe i taget, och minst ett test ska bli rött varje gång:

- **Grindarna:** två grindar i fel ordning; `<` mot `<=` på en väntan; `seconds_since_sun <= 0.0` som `< 0.0`; solregeln jämförd med `==`; en null `sunHeat` som inte blir 0; `indoor_partial` som räknar avstängda givare.
- **Det kalla huset:** fel klocka hålls på noll; `seconds_cold` nollas inte vid en ny orsak; `and not warming` tappat; `>=` mot `>` mot rumsmålet.
- **`fellShort`:** `top + margin` för `top - margin`; `cap` ignorerat; `>=` för `>` på tilloppsfelet.
- **`raiseCurveAt`:** potensen på hela uttrycket; `/ 0.02` tappat; flytten till `balance - 1.0` också för negativ korrigering; `room` räknat utan lutningens del när `slopeToo` är falskt; lutningen flyttad fast `slopeToo` är falskt.
- **Regressionen:** `level_fit` matad med `dt` i stället för 0; lutningen flyttad utan `identifiable`; `pull` utan `min(1.0, …)`; rotationen efteråt tappad.
- **Mättad balans:** klockan nollas inte efter knuffen; heltalsdivision i timmarna; knuffen varje cykel i stället för en gång per `learnSaturatedSeconds`.
- **`learn`:** `learnHours` räknas bara i ena grenen; soltermens korrigering med fel tecken; `LEARN_SUN` säger andelen där timmarna ska stå; `learn_enabled` av ger inte `"off"`; `"sun_off"` tappat.
- **`tableStatus`:** kontrollerna i fel ordning.

### Kantfall i handtesterna

- Varje väntan exakt på gränsen, på båda sidor.
- `indoorSlow` null och `dt <= 0`.
- En grind som stänger före en annan som också är stängd: den första ska svara.
- Korrigering i väder över balansen, där kurvan är platt.
- Balansen och lutningen i sina stopp.
- `tableFit` null, och en anpassning med för kort kedja.

### Det som inte testas här

- `calibrateExpectedDelta`, och därmed `LEARN_DELTA` i den öppna grenen: steg 19.
- Att `step()` anropar metoderna i rätt ordning: steg 20.

# Delivery Steps

### ✓ Step 1: Referenslösning och facit för steg 18
`steg/18-inlarningen-grindarna/resources/` har facit ur routerns `main`, och en referenslösning finns utanför repot.

- Läs Pythontesterna som rör metoderna (`TestLearningGates`, `TestTheHousesOwnWait`, `TestTheLevelFollowsTheRecentError`, `TestTurningTheCurve`, `test_learning_status.py`, `test_cold_boiler.py`, `test_table_learning.py`) i klonen och anteckna vilka som går att översätta utan `step()`.
- Skriv referenslösningen för de tolv metoderna i den tillfälliga mappen, utanför repot. Den committas aldrig och visas inte.
- Lägg `learning_and_gates(core, rng)` i `verktyg/facit.py`, anropad sist i `main()`, med grenräknare för varje grindkod, varje orsak, de fem svaren ur `table_status` och utgångarna ur `_learn`.
- Lägg raden `("18-inlarningen-grindarna", "controller")` i stegtabellen så att `controller.py` kopieras in.
- Facitraderna för `_learn` utelämnar `LEARN_DELTA` och `delta_scale` där deltat kalibreras.
- Kör `python3 verktyg/facit.py <klonen>/heating` två gånger och kontrollera att filerna blir lika och att inget under `steg/01` till `steg/17` har ändrats. Ändras något där: stanna och säg vilka tester som kan bli röda.

### ✓ Step 2: Skalet och STEG.md
Steg 18 har sitt tomma skal i `src/main` och en `STEG.md` att koda mot, och steg 1–17 är fortfarande gröna.

- Skapa `src/main/java/se/sodalen/heating/house/Gate.java`: posten `Gate(String why, Double left)`.
- Lägg stubbarna sist i `HeatingController.java` under rubriken `// --- Steg 18: inlärningen och dess grindar ---`, med signaturerna i planen, tomma kroppar och `STEG.md`:s kommentar bredvid. Inga befintliga rader ändras, och din `equals`-ändring lämnas som den är.
- `calibrateExpectedDelta` får kommentaren att den skrivs i steg 19.
- Skriv `steg/18-inlarningen-grindarna/STEG.md` efter mallen från steg 17: originalets rader och anropen i `step()`, de elva delarna, vad testerna väntar sig, där Python och Java skiljer sig, ordningen att skriva i, och det kluriga per metod.
- Kör hela sviten i kopian med skalet på plats och `steg=17`: allt ska vara grönt som förut.

### * Step 3: Handtesterna i LearningTest
`LearningTest` har en `@Nested`-klass per metod med svenska visningsnamn, grön mot referensen och begripligt röd mot skalet.

- Skriv `steg/18-inlarningen-grindarna/java/se/sodalen/heating/house/LearningTest.java` med hjälparna överst (`made`, `inputs`, en `cycle` för testerna som behöver flera cykler, och en hjälpare som ger ett tydligt fel när `evidenceGate` svarar null).
- Klasser i `STEG.md`:s ordning: `fellShort`, `warming`, `coldUntilTarget`, `evidenceGate`, `evidenceGatesOpen` och `mayLearn`, `raiseCurveAt`, `learnOffsetAndSlope`, `learnFromSaturatedOffset`, `tableStatus` och `tableSteers`, `learn`.
- Översätt Pythontesterna från steg 1 i planen, och skriv resten ur koden: varje grind för sig, varje väntan på sin gräns, ordningen mellan grindarna.
- Testerna för `learn` säger ingenting om `LEARN_DELTA` eller `deltaScale` i grenen som lämnar över till `calibrateExpectedDelta`.
- Kör i kopian med `steg=18`: grönt med referensen i stubbarna, rött utan kompileringsfel med bara skalet.

###   Step 4: SameAsPython, mutanterna och incheckningen
Steg 18 är jämfört med Python, prövat mot felöversättningar och incheckat lokalt.

- Lägg `SameAsPython` med `@Tag("python")` sist i `LearningTest`, ett parametriserat test per facitfil, med `Stored` för de typade värdena.
- Kör hela sviten i kopian mot referensen: steg 1–18 gröna. Kör `./gradlew utanPython` och se att `SameAsPython` hoppas över.
- Bryt referensen på ett ställe i taget enligt listan under Testning och se minst ett test bli rött varje gång. Lägg till ett handtest där en mutant överlever, och redovisa de likvärdiga med skälet.
- Uppdatera `README.md`: "tester klara" på rad 18, och att `table_status` och `table_steers` flyttade dit från steg 19.
- Committa lokalt på svenska: `steg/18-inlarningen-grindarna/`, `verktyg/facit.py` och `README.md`. Skalet i `src/main` lämnas ocommittat åt dig, och ingenting pushas.
- Rapportera antalet handtester och facitfall, mutanternas utfall, och de fällor i steget som är värda att känna till innan du börjar.