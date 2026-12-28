# Steg 21: Skuggläge

> **Del:** paketet `se.sodalen.heating.shadow`. Det finns inget
> Pythonoriginal: det här är nytt. Tjänsten räknar om Home Assistants senaste
> reglercykel med din regulator och jämför med vad Python svarade. Den styr
> aldrig ventilen, brännaren eller Shellyn.

Så hänger det ihop:

```text
Home Assistant --REST--> HomeAssistantClient --ShadowCycle--> ShadowService
                                                                   |
                                                             ShadowSnapshot
                                                                   v
                                    appen <--REST och WebSocket-- ShadowServer
```

Tre delar att skriva. Posterna är redan klara:

- **`HomeAssistantClient`:** hämtar den senaste cykeln ur HA som en
  `ShadowCycle`.
- **`ShadowService`:** stoppar in cykelns tuning, tillstånd och mätvärden i
  en `HeatingController`, kör `step` och lägger svaret bredvid Pythons i en
  `ShadowSnapshot`. Håller också reda på om cykeln är ny, gammal eller
  saknas.
- **`ShadowServer`:** visar den senaste snapshoten på
  `GET /api/v1/shadow` och skickar varje ny på WebSocket
  `/api/v1/shadow/live`. Samma JSON på båda.

## Testerna väntar sig

```java
public class HomeAssistantClient implements ShadowDataSource {
    public HomeAssistantClient(URI baseUri, String token, String circuit)
    public ShadowCycle fetch() throws IOException       // IOException också när HA svarar något annat än 200
}

public class ShadowService implements AutoCloseable {
    public ShadowService(ShadowDataSource dataSource)               // datorns klocka, klar i skalet
    public ShadowService(ShadowDataSource dataSource, Clock clock)
    public ShadowSnapshot pollOnce()                                // hämta, jämför, spara, berätta
    public ShadowSnapshot latest()                                  // null före den första
    public void addListener(Consumer<ShadowSnapshot> listener)
    public void start()                                             // pollOnce direkt, sedan var femte sekund
    public void close()
}

public class ShadowServer implements AutoCloseable {
    public ShadowServer(int port)                                   // 0: datorn väljer en ledig port
    public void publish(ShadowSnapshot snapshot)
    public void start()                                             // bara på 127.0.0.1
    public int port()
    public void close()
}
```

Fälten i klasserna väljer du själv.

`HeatingController.step` är paketprivat sedan steg 20. `shadow` är ett annat
paket, så gör den `public`.

## Ordning

1. **`HomeAssistantClient`** (`HomeAssistantClientTest.TheFetch`)
   1. Spara de tre värdena i konstruktorn.
   2. Skicka anropet och läs svaret som text.
   3. Kasta `IOException` när statuskoden inte är 200.
   4. Gör om `service_response` i svaret till en `ShadowCycle`.
2. **`ShadowService`, jämförelsen** (`ShadowServiceTest.TheComparison`)
   1. Spara källan och klockan i konstruktorn.
   2. Bygg `Tuning`, `LearnedState` och `ControlInputs` ur cykeln.
   3. Kör `step` och fyll en `ShadowValues` ur `ControlOutput`.
   4. Fyll en `ShadowValues` till ur `pythonOutput`.
   5. Räkna skillnaderna och sätt ihop en `ShadowSnapshot`.
3. **Samma cykel igen** (`TheSameCycle`): räkna bara om när `cycleId` eller
   `sourceInstanceId` är ny.
4. **Status** (`TheStatus`): tabellen här under.
5. **Lyssnarna och `start`** (`TheListeners`).
6. **`SameAsPython`**: ett fall ur steg 20:s facit genom hela tjänsten.
7. **`ShadowServer`, REST** (`ShadowServerTest.TheRest`)
8. **`ShadowServer`, WebSocket** (`TheLiveFeed`): först den senaste
   snapshoten när någon ansluter, sedan varje ny.

Kör en grupp i taget:

```text
./gradlew test --tests '*HomeAssistantClientTest'
./gradlew test --tests '*ShadowServiceTest$TheComparison'
```

## Status

| Status | När |
|---|---|
| `fresh` | cykeln är högst 90 sekunder gammal (`sampledAt` mot klockan) |
| `stale` | cykeln är äldre än 90 sekunder, också när den hämtas igen |
| `unavailable` | källan kastade `IOException`; de senaste värdena står kvar och `error` är felets text |
| `error` | cykeln går inte att räkna, till exempel okänd `schemaVersion`; `java` är `null` och `error` säger varför |

## Klurigt

- **HTTP utan bibliotek:** `java.net.http.HttpClient`, med
  `HttpRequest.newBuilder(uri)` och `BodyHandlers.ofString()`. `send` kastar
  också `InterruptedException`, som `fetch` inte får släppa ut: sätt tillbaka
  flaggan med `Thread.currentThread().interrupt()` och kasta `IOException`.
- **Jackson** läser JSON till poster: `mapper.readTree(text)` ger ett träd
  och `mapper.treeToValue(nod, ShadowCycle.class)` en post. `Instant` kräver
  `registerModule(new JavaTimeModule())`.
- **Klockan:** fråga `clock.instant()`, aldrig `Instant.now()`. Testerna
  ställer klockan själva.
- **Talen ur kartorna** är `Object`: ibland `Integer`, ibland `Double`. Gå
  genom `Number` och `doubleValue()`, och låt `null` förbli `null`.
- **Pythonnamnen:** `indoor` i `ShadowValues` är `indoor_fused`, `outdoor` är
  `outdoor_filtered` och `position` är `position`, i båda regulatorerna.
  `flow` och `returns` finns inte i utdata utan tas ur `inputs` (`flow` och
  `ret`) på båda sidor.
- **Skillnaden** är Java minus Python, med samma nycklar som fälten i
  `ShadowValues` (`"flowSetpoint"`). Saknas ett av talen finns ingen nyckel.
  Ingen gräns för godkänt i det här steget.
- **Tiden i JSON** ska vara text, `"2026-12-11T20:30:00Z"`. Jackson skriver
  annars ett tal: stäng av `SerializationFeature.WRITE_DATES_AS_TIMESTAMPS`
  och ge servern din mapper med
  `config.jsonMapper(new JavalinJackson(mapper, false))`.
- **Javalin 7** tar vägarna i `Javalin.create(config -> ...)`:
  `config.routes.get(...)` och `config.routes.ws(...)`. Med
  `app.start("127.0.0.1", port)` når bara datorn själv servern.
- **Flera trådar:** `publish` anropas från en tråd medan klienter ansluter
  från andra. Håll dem i `ConcurrentHashMap.newKeySet()` och den senaste
  snapshoten i ett `volatile`-fält.

## Kontraktet med Home Assistant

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

HA-token stannar i tjänsten och lämnas aldrig till appen. Servern ska bara
nås genom en autentiserad reverse proxy, med samma skydd för REST och
WebSocket.

## Kvar till senare

- **Resten av `stateBefore`.** Bara `LearnedState` kan läsa Pythons sparade
  tillstånd i Java. `HouseModel`, `Ensemble`, `ValveMap` och `PointTable` kan
  det inte än, och `since_fit`, `starved` och `burner_lead` är paketprivata i
  regulatorn. Testerna kräver därför bara `learned`. Resten behövs innan
  jämförelsen med huset betyder något, och får egna tester.
- **HA-tjänsten** `get_shadow_cycle` finns inte i Pythonintegrationen än.
  Testerna använder localhost och påhittade cykler; inget anropar huset.
- **En `main`** som kopplar ihop de tre delarna.
