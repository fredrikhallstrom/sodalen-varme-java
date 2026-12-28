# Steg 22: Hela tillståndet

> **Originalet:** `from_dict` i [`points.py`](points.py),
> [`valvemap.py`](valvemap.py) och [`thermal.py`](thermal.py), och
> `ControlInputs` och `SensorReading` i [`model.py`](model.py).

I steg 21 började regulatorn varje cykel med ett tomt hus, en tom ventilkarta
och en tom kurvtabell. Pythons regulator har lärt sig i månader. Här läser du
in det den vet, så att Java räknar från samma läge. Då betyder en skillnad i
skugglägets svar något.

Du skriver sju metoder som alla gör samma sak: tar en karta ur JSON och ger
tillbaka ett objekt. Sist kopplar du in dem i `ShadowService`.

## Testerna väntar sig

Skalen ligger redan i dina klasser, med tomma svar:

```java
// curve
public static Cell fromDict(Map<String, ?> data)                       // Cell
public static PointTable fromDict(Map<String, ?> data)                 // PointTable
// valve
public static ValveMap fromDict(Map<String, ?> data)                   // ValveMap
// house
public static HouseModel fromDict(Map<String, ?> data, double horizonSeconds)
public static SensorReading fromDict(Map<String, ?> data)
public static ControlInputs fromDict(Map<String, ?> data)
public void restoreRuntime(Map<String, ?> runtime)                     // HeatingController
```

## Ordning

1. **Kurvtabellen** (`PointTableFromDictTest`)
   1. `Cell.fromDict` (`TheCell`): sex tal. Börja här, den är minst.
   2. `PointTable.fromDict` (`TheTable`): en cell per nyckel.
2. **Ventilkartan** (`ValveMapFromDictTest`): två listor och två tal.
3. **Mätvärdena** (`ControlInputsFromDictTest`)
   1. `SensorReading.fromDict` (`TheSensor`).
   2. `ControlInputs.fromDict` (`TheMeasurements`, `TheSwitches`,
      `TheForecast`). Flytta hit det du redan har i `controlInputs` i
      `ShadowService`, och fyll på.
4. **Husmodellen** (`HouseModelFromDictTest`): den största. Ta klockorna
   (`TheClocks`) först, sedan summorna (`TheSums`) och sist
   anpassningarna (`TheFits`). `WhatIsMissing` kontrollerar ett tomt hus.
5. **Det sista i regulatorn** (`RestoreRuntimeTest`): två värden.
6. **Koppla ihop** i `ShadowService.compare`: läs in delarna, skicka dem till
   `HeatingController` i stället för `null`, anropa `restoreRuntime`, och
   byt din `controlInputs` mot `ControlInputs.fromDict`.
7. **`SameAsPython`** (`WholeStateTest`): 55 hela cykler genom tjänsten.

Kör en klass i taget:

```text
./gradlew test --tests '*PointTableFromDictTest'
```

## Kartan i JSON

```json
{
  "learned": {},
  "points": {
    "-4:2": {"w": 6.5, "m": 24.25, "q": 3.5, "o": -7.125, "v": 4.5, "a": 1.75}
  },
  "valve_map": {
    "share": [null, 0.03],
    "weight": [0.0, 5400.0],
    "shadow_error": 2.5,
    "shadow_seconds": 900.0
  },
  "house": {
    "fit": {}, "steady": {}, "night": {},
    "window": [300.0, 1.0, 2.0, 3.0, 4.0, 5.0, 6.0],
    "day": [[600.0, 1.0, 2.0, 3.0, 4.0, 5.0, 6.0, 21.0]],
    "since_steady": 1200.0,
    "stretch": [7.0, 6.0, 5.0, 4.0, 3.0, 2.0, 20.75],
    "last_indoor": 20.9,
    "seconds_since_sample": 300.0,
    "observed_hours": 52.5
  },
  "runtime": {"starved": false, "burner_lead": 1800.0}
}
```

`share` och `weight` har egentligen 21 tal var (`BANDS`).

## Klurigt

- **Hjälparna finns:** `Parsing.asMapping`, `asFloat(värde, standard)` och
  `asOptionalFloat` gör nästan allt. `asOptionalFloat` låter `null` förbli
  `null`, och `asFloat` ger standardvärdet. Välj rätt: ett band utan data
  är `null`, inte 0.
- **Listor:** `if (data.get("share") instanceof List<?> share)` frågar om det
  är en lista och ger den ett namn på samma gång. Talen i den är `Object`.
- **Privata fält:** en `static` metod inne i klassen når `cell.weight`, även
  om fältet är `private`. Skapa ett tomt objekt och fyll i det.
- **Nyckeln `"-4:2"`** är facket och delen av dygnet. `split(":")` och
  `Integer.parseInt`. Facket kan vara negativt.
- **Ja och nej som saknas:** `Boolean.TRUE.equals(x)` är falskt för `null`.
  Det passar `sweeping`, men `heating_enabled` och givarens `active` är
  sanna om inget annat sägs.
- **Prognosen** är en lista av par: `[1.0, {"outdoor": -4.0, "wind": 3.0,
  "bearing": 180.0, "sun": 0.25, "hour": 13.0}]`. Timmarna först, vädret sedan.
- **Husets anpassningar** är `final` i `HouseModel`. Skriv en privat
  konstruktor som tar emot de tre. `MultiRegression.fromDict` vet inte vilka
  priorer och golv en anpassning har: ge den dem med `configure`, samma som
  `houseFit`, `steadyFit` och `nightFit` gör.
- **`dayTotals` sparas inte.** Summera de sju första talen i varje intervall
  i `day`. Det åttonde är innetemperaturen vid starten.
- **`observed_hours`** räknas bara om driftens anpassning har någon vikt.
  Annars 0.

## När en Pythonjämförelse är röd

Namnet säger vad svaret beror på i just den cykeln:

```text
hus-1 cykel 45, beror på house forecast.sun boiler
```

Är alla röda är det något stort. Är bara de med `points` röda, titta i
`PointTable.fromDict` och på hur den kopplas in.

## Det som inte läses in

- **Prognosens vikter** (`Ensemble`). Home Assistant väger ihop källorna
  före cykeln, så den färdiga prognosen ligger i `inputs`.
- **Tabellens senaste anpassning och tiden sedan den.** De påverkar nästa
  cykel, inte den här, och skugglägets regulator lever bara en cykel.
- **Gamla sparformat** av husmodellen (`_with_squares`, `_sun_in_walls`).
  Python har redan räknat om dem innan cykeln skickas.

Facit räknas fram i sluten slinga, och verktyget kräver att en
Pythonregulator som byggts upp ur samma JSON svarar som originalet. Det är så
vi vet att listan ovan stämmer.
