# Steg 24: Spring Boot

> **Del:** paketet `se.sodalen.heating.shadow`, samma som steg 21 och 23. Det
> finns inget Pythonoriginal.

Samma program som i steg 23, men Spring Boot kopplar ihop delarna.
Regulatorn, `HomeAssistantClient` och `ShadowService` rör du inte. JSON-svaret
och adresserna ska vara desamma som förut.

| Steg 23, för hand | Steg 24, Spring |
|---|---|
| `ShadowSettings.fromEnvironment` | `application.properties` och `ShadowProperties` |
| `new HomeAssistantClient(...)` i `main` | en `@Bean` i `ShadowConfiguration` |
| tråden i `ShadowService.start` | `@Scheduled` i `ShadowPolling` |
| `ShadowServer`, REST | `ShadowController` |
| `ShadowServer`, WebSocket | `ShadowLiveFeed` och `ShadowWebSocket` |
| `ShadowApp` | `ShadowApplication` |

Javalinversionen ligger kvar tills den här är grön. Sedan tas den bort.

## Tanken

I steg 23 skrev du `new` på allt och skickade in delarna i varandra. Här
skapar Spring objekten. Ett sådant objekt kallas en **böna** (bean). Behöver en
klass en annan skriver du den som parameter i konstruktorn, och Spring skickar
in den. Det heter *dependency injection*.

Annoteringarna talar om för Spring vad som är vad:

| Annotering | Sätts på | Betyder |
|---|---|---|
| `@SpringBootApplication` | `ShadowApplication` | börja här, leta igenom paketet |
| `@ConfigurationProperties("shadow")` | `ShadowProperties` | fyll i från raderna som börjar på `shadow.` |
| `@Configuration` | `ShadowConfiguration`, `ShadowWebSocket` | här finns inställningar för Spring |
| `@Bean` | en metod i en sådan klass | det som returneras blir en böna |
| `@EnableConfigurationProperties(ShadowProperties.class)` | `ShadowConfiguration` | gör recorden till en böna |
| `@EnableScheduling` | `ShadowConfiguration` | slå på `@Scheduled` |
| `@Component` | `ShadowPolling`, `ShadowLiveFeed` | skapa en böna av klassen |
| `@Scheduled(...)` | `poll` | kör metoden om och om igen |
| `@RestController` | `ShadowController` | svarar på HTTP, returvärdet blir JSON |
| `@GetMapping(PATH)` | `latest` | den här metoden svarar på GET |
| `@EnableWebSocket` | `ShadowWebSocket` | slå på WebSocket |

## Ordning

1. **`ShadowProperties`** (`ShadowPropertiesTest`): kontrollerna och
   `toString`.
2. **`ShadowController`** (`ShadowControllerTest`): 503 före den första
   snapshoten, sedan 200.
3. **`application.properties`**, `ShadowApplication` och
   `ShadowConfiguration`, sedan testet `TheRest` i `ShadowApplicationTest`.
4. **`ShadowPolling`** (`ThePolling`, tar elva sekunder).
5. **`ShadowLiveFeed`** och `ShadowWebSocket` (`TheLiveFeed`).
6. **Hela programmet** (`ShadowProgramTest`).

```text
./gradlew test --tests '*ShadowPropertiesTest*'
./gradlew test --tests '*ShadowApplicationTest$TheRest'
```

`ShadowApplicationTest` startar hela Spring. Är något fel kopplat blir alla
dess tester röda med samma fel. Läs den sista raden som börjar med `Caused by`.

## application.properties

Skapa filen `src/main/resources/application.properties`. Mappen finns inte än.

```properties
shadow.home-assistant=${HA_URL:}
```

`${HA_URL:}` betyder miljövariabeln `HA_URL`, eller det som står efter
kolonet om den saknas: här ingenting. Spring översätter `home-assistant` till
fältet `homeAssistant`. Skriv på samma sätt:

| Rad | Värde |
|---|---|
| `shadow.token` | `HA_TOKEN`, annars tomt |
| `shadow.circuit` | `HA_CIRCUIT`, annars tomt |
| `server.address` | `127.0.0.1` |
| `server.port` | `SHADOW_PORT`, annars 8090 |

## Klurigt

- **Glöm inte kolonet.** Med `${HA_TOKEN}` och ingen variabel blir token
  texten `${HA_TOKEN}`, och programmet startar som om allt vore bra.
- **Kontrollen i en record** skrivs i en kompakt konstruktor:
  `public ShadowProperties { ... }`, utan parameterlista. Kasta
  `IllegalArgumentException` med variabelns namn, som `"HA_TOKEN saknas"`.
  Både `null`, tomt och bara mellanslag räknas som att det saknas. En `URI`
  kan också vara tom.
- **503:** `ResponseEntity.status(503).build()` är ett svar utan innehåll, och
  `ResponseEntity.ok(...)` är 200 med innehåll.
- **`server.address`:** utan den lyssnar Spring på hela nätet.
- **Sekunder:** `@Scheduled` räknar i millisekunder om du inte skriver
  `timeUnit = TimeUnit.SECONDS`. Använd `fixedDelay` och
  `ShadowService.POLL_INTERVAL_SECONDS`. Spring anropar `poll`, så
  `ShadowService.start` ska inte anropas.
- **Klienterna i `ShadowLiveFeed`** kommer och går på andra trådar än den som
  skickar. Spara dem i en `ConcurrentHashMap` med `session.getId()` som nyckel.
- **Två trådar får inte skicka till samma klient samtidigt.** Slå in den i
  `new ConcurrentWebSocketSessionDecorator(session, 5000, 1 << 20)` och spara
  den i stället.
- **En klient som försvunnit** får `sendMessage` att kasta. Fånga felet och ta
  bort klienten, så att de andra ändå får sitt.
- **Två Jackson:** Spring Boot 4 använder Jackson 3, som ligger i
  `tools.jackson`. `HomeAssistantClient` använder Jackson 2 i
  `com.fasterxml.jackson`. Båda får finnas samtidigt, men se till att
  `ShadowLiveFeed` importerar den från `tools.jackson`.

## Kör det

Sätt miljövariablerna som i steg 23 och kör:

```text
./gradlew bootRun
```

`./gradlew bootJar` bygger **en enda jar med allt i**, i `build/libs`. Den
startas med `java -jar build/libs/sodalen-varme-0.1.jar`. Den som heter
`-plain` innehåller bara dina egna klasser och går inte att starta.
