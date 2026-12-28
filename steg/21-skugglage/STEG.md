# Steg 21: Skuggläge

> **Del:** `se.sodalen.heating.shadow`. Java-tjänsten räknar en kopia av
> Home Assistants senaste reglercykel och jämför med Pythonens utdata. Den
> styr aldrig ventilen, brännaren eller Shellyn.

## Två REST-gränser

Java hämtar en cykelsnapshot från Home Assistant med bearer-token genom dess
services-REST-API:

```text
POST /api/services/sodalen_heating/get_shadow_cycle?return_response
{"name": "Huset"}
```

Tjänsten är läsande och kräver ett kretsnamn. HA:s bearer-token skyddar
anropet; Home Assistant omsluter svaret enligt sitt vanliga service-response-
format. Snapshoten skapas i den riktiga Python-cykeln: `inputs` och
`stateBefore` fångas efter
att indata lästs, men före `controller.step`; `pythonOutput` fångas direkt
efteråt. Därmed får Java exakt samma mätningar, tuning och lärt tillstånd,
även om den missar en pollingrunda.

```json
{
  "schemaVersion": 1,
  "sourceInstanceId": "unik-id-för-denna-ha-start",
  "cycleId": 42,
  "sampledAt": "2026-12-11T20:30:00Z",
  "tuning": {},
  "inputs": {},
  "stateBefore": {
    "learned": {},
    "house": {},
    "forecast": {},
    "valve_map": {},
    "points": {},
    "runtime": {
      "since_fit": 3600.0,
      "starved": false,
      "burner_lead": 1800.0
    }
  },
  "pythonOutput": {}
}
```

`tuning`, `inputs`, tillståndsdelarna och `pythonOutput` använder Pythonens
fält och serialiseringsformat. `sourceInstanceId` skiljer omstartade HA-
processer åt; `cycleId` ökar inom en process. Endast den senaste cykeln
behöver ligga i minnet: Java återställer `stateBefore` och spelar om just
den cykeln, i stället för att försöka komma ikapp med gamla cykler.
`stateBefore.runtime.since_fit` kan vara `null` när Pythonens värde är
oändlighet; Java återställer då motsvarande oändliga startvärde. Runtime
innehåller även `starved`, `burner_lead`, `house_balance` och
`house_night_balance`.

Java exponerar senaste jämförelsen här:

```text
GET /api/v1/shadow
WS  /api/v1/shadow/live
```

Båda transporterna skickar samma JSON för en snapshot. JSON har
`schemaVersion`, `sourceInstanceId`, `cycleId`, `sampledAt`, `status`,
`reference`, `java`, `differences` och eventuellt `error`. Status är
`fresh`, `stale`, `unavailable` eller `error`. Saknade mätvärden förblir
`null`; differenser räknas bara när båda sidor har ett numeriskt värde och
är `java - reference`. Det finns ingen tolerans eller godkändgräns i detta
steg.

Tjänsten pollar HA var femte sekund, men stegar bara en ny cykel: ett nytt
`cycleId`, eller en ny `sourceInstanceId`. Samma cykel en gång till ger samma
uträkning och är fortfarande `fresh`. Status följer dessa regler:

| Status | När |
|---|---|
| `fresh` | cykeln är högst 90 sekunder gammal (`sampledAt` mot klockan) |
| `stale` | cykeln är äldre än 90 sekunder, också när den hämtas igen |
| `unavailable` | källan kastade `IOException`; de senaste värdena står kvar och `error` är felets text |
| `error` | cykeln går inte att räkna, till exempel okänd `schemaVersion`; `java` är `null` och `error` säger varför |

`ShadowService` har en konstruktor till, som tar en `java.time.Clock`. Fråga
den med `clock.instant()`, aldrig `Instant.now()`: testerna ställer klockan
själva. Den korta konstruktorn tar datorns klocka. HA-token stannar i tjänsten;
den lämnas aldrig till appen. HTTP-servern binder till loopback och ska
endast nås genom en autentiserad reverse proxy. REST och WebSocket ska ha
samma åtkomstskydd.

## Det här steget återställer bara `learned`

Ur `stateBefore` finns i dag bara `LearnedState.fromDict` i Java.
`HouseModel`, `Ensemble`, `ValveMap` och `PointTable` har inget sätt att läsa
Pythonens sparade tillstånd, och `since_fit`, `starved` och `burner_lead` är
paketprivata i regulatorn. Testerna kräver därför bara `learned`. Resten
behövs innan skuggläget jämförs med huset, och får egna tester.

`HeatingController.step` är paketprivat sedan steg 20. `shadow` är ett annat
paket, så gör den `public`.

`HomeAssistantClient.fetch()` kastar `IOException` när HA svarar något annat
än 200.

## Java-typer

- `ShadowCycle`: den versionsmärkta cykeln från HA.
- `ShadowValues`: jämförbara värden från vardera regulatorn.
- `ShadowSnapshot`: gemensamt svar för REST och WebSocket.
- `ShadowDataSource` / `HomeAssistantClient`: utbytbar källa och HA:s REST-
  klient.
- `ShadowService`: hämtar, återställer och räknar en ny cykel.
- `ShadowServer`: Javalin-servern och sändning av samma snapshot till
  WebSocket-klienter.

Javalin 7.3.0 används för HTTP/WebSocket och Jackson. Fyll i skeletten; de
returnerar ännu bara tomma värden.

`HomeAssistantClient.fetch()` hämtar cykeln. `ShadowService` har
`pollOnce()`, `latest()`, `addListener()`, `start()` och `close()`.
`ShadowServer` har `publish()`, `start()`, `port()` och `close()`.

## Kör

```text
./gradlew compileTestJava -Psteg=21
./gradlew utanPython -Psteg=21 --tests 'se.sodalen.heating.shadow.*'
```

`ShadowServiceTest` använder en syntetisk cykel med värden från steg 20:s
Pythonfacit. `ShadowServerTest` använder bara localhost och syntetiska
snapshots; inget test anropar HA eller huset.
