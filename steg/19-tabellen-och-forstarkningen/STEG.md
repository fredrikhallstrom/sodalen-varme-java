# Steg 19: Regulatorn – tabellen och förstärkningen

> **Originalet:** [`controller.py`](controller.py), tabellens insamling och
> anpassning (`_collect_point`, `_refresh_table_fit` och `_steer_toward_table`),
> deltats kalibrering (`_calibrate_expected_delta`) och ventilens
> förstärkning (`_learn_gain`). De följer på inlärningsgrindarna i steg 18.

Steg 18 lärde kurvan från husets rumstemperaturfel. Här kommer de andra
inlärarna: tabellen samlar stabila driftpunkter och låter en begränsad
anpassning påverka kurvan, deltat lär sig vad som är normalt när huset håller
rumsmålet, och förstärkningen lär sig hur mycket tilloppet ändras per
procentenhet ventilöppning.

## Metoder

Alla metoder ligger kvar i `se.sodalen.heating.house.HeatingController`.
Skeletten finns sist i klassen; skriv logiken där.

```java
void calibrateExpectedDelta(ControlInputs inputs, double demand, double indoorSlow, double dt)
Rules tableRules()
List<Bin> tableBins()
void collectPoint(ControlInputs inputs, double dt, double demand, Double indoor, Double indoorSlow,
                  double flowSetpoint, double position, ControlOutput output)
void refreshTableFit(double dt)
boolean houseBalanceSteers()
void steerTowardTable(double dt)
void learnGain(ControlInputs inputs, double dt, double flowSetpoint, double position)
```

Inga nya fält behövs. Använd befintligt `Tuning`, `LearnedState`, `PointTable`,
`CurveFit`, `HouseModel` och `ValveMap`.

## Ordning

1. `calibrateExpectedDelta`: bara kalibrera när tillopp/retur, deltafilter,
   stabilt flöde, innetemperatur och deltavikt ger ett läsbart prov. Mata
   `deltaScale` med deltats vikt som provtid.
2. `tableRules` och `tableBins`: översätt tabellens tuning till `Rules` och
   lämna tabellens nuvarande fack med de reglerna.
3. `collectPoint`: börja med `evidenceGate`; kontrollera sedan temperaturband,
   innetrend och utetrend. Nollställ stabilitetsklockan vid stängd grind.
   Samla inte en punkt förrän stabilitetskravet är uppfyllt.
4. `refreshTableFit`: uppdatera timern och beräkna om tabellanpassningen när
   intervallet gått. Uppdatera även husets dag- och nattbalans med samma
   förtroendegrind som sparläget använder. Ingen använd mätning betyder ingen
   tabellanpassning.
5. `houseBalanceSteers`: husets nattbalans styr bara när inställningen tillåter
   det, balansen finns och dess osäkerhet är inom gränsen.
6. `steerTowardTable`: följ anpassningen långsamt, begränsat per dygn. En
   tabell som är avstängd, inte får lära, saknar styrbar kedja eller får
   `dt <= 0` ska inte flytta kurvan.
7. `learnGain`: lär bara under stabila, tillåtna förhållanden. Med pannans
   temperatur används ventilkartan; utan den används regressionen över
   ventilläge och tillopp. Följ statusorsakernas ordning i Python.

## Tester

Kör den här delen utan Pythonjämförelser medan implementationen växer:

```text
./gradlew utanPython -Psteg=19 --tests 'se.sodalen.heating.house.TableAndGainTest'
```

Kör sedan alla steg:

```text
./gradlew test -Psteg=19
```

Pythonens implementation är sparad här som `controller.py`. Facitfilerna
genereras från routerprojektets aktuella Pythonkod med
`python3 verktyg/facit.py <sökväg-till-heating/>`. Jämförelserna ligger i den
taggade nästlade testklassen `SameAsPython` och körs med hela testsamlingen.
