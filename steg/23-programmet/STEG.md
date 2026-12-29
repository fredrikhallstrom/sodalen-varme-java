# Steg 23: Programmet

> **Del:** paketet `se.sodalen.heating.shadow`, samma som steg 21. Det finns
> inget Pythonoriginal.

Klienten, tjänsten och servern är klara, men ingen startar dem. Här skriver
du det som gör dem till ett program: en klass som läser inställningarna, en
som kopplar ihop delarna, och en `main`.

```text
miljövariabler --> ShadowSettings --> main --> ShadowApp
                                                  |
                       HomeAssistantClient --> ShadowService --> ShadowServer
```

## Testerna väntar sig

Skalen ligger redan i `src/main`:

```java
public record ShadowSettings(URI homeAssistant, String token, String circuit, int port) {
    public static final int DEFAULT_PORT = 8090;
    public static ShadowSettings fromEnvironment(Map<String, String> environment)
    public String toString()                                    // allt utom token
}

public class ShadowApp implements AutoCloseable {
    public ShadowApp(ShadowDataSource dataSource, int port)
    public void start()
    public int port()
    public void close()
    public static void main(String[] args)
}
```

Fälten i `ShadowApp` väljer du själv.

## Ordning

1. **`ShadowSettings`** (`ShadowSettingsTest`)
   1. Läs de fyra värdena (`TheEnvironment`).
   2. Säg ifrån när något är fel (`WhatIsWrong`).
   3. Håll token hemlig (`TheSecret`).
2. **`ShadowApp`** (`ShadowAppTest`)
   1. Konstruktorn, `start` och `port` (`TheWiring`).
   2. `close` (`TheEnd`).
   3. `main` (`TheProgram`).

Kör en grupp i taget:

```text
./gradlew test --tests '*ShadowSettingsTest$TheEnvironment'
./gradlew test --tests '*ShadowAppTest$TheWiring'
```

## Miljövariablerna

En miljövariabel är ett namn och en text som programmet får med sig när det
startas. Java läser dem med `System.getenv()`, som ger en
`Map<String, String>`. Testerna skickar in en egen karta.

| Variabel | Fält | Om den saknas eller är tom |
|---|---|---|
| `HA_URL` | `homeAssistant` | fel |
| `HA_TOKEN` | `token` | fel |
| `HA_CIRCUIT` | `circuit` | fel |
| `SHADOW_PORT` | `port` | `DEFAULT_PORT` |

Porten ska vara ett heltal från 0 till 65535. Fel betyder en
`IllegalArgumentException` med variabelns namn i texten, till exempel
`"HA_TOKEN saknas"`.

## Klurigt

- **Tre variabler, samma kontroll:** skriv en liten privat hjälpare som
  hämtar ett värde och kastar om det saknas eller är tomt (`isBlank`).
- **Porten:** `Integer.parseInt("hej")` kastar redan ett fel, men texten säger
  inte vilken variabel det gäller. Fånga det och kasta ett eget.
- **En record skriver ut alla sina fält**, token också. En utskrift i en logg
  räcker för att den ska läcka. Därför en egen `toString`.
- **Lyssnaren:** servern har `publish(ShadowSnapshot)` och tjänsten vill ha en
  `Consumer<ShadowSnapshot>`. Det passar ihop med `server::publish`, samma
  sorts pil som `this::pollOnce` i `ShadowService.start`.
- **Ordningen:** koppla lyssnaren i konstruktorn, före `start`, annars kan den
  första snapshoten missas. Starta servern före tjänsten: är porten upptagen
  kastar servern ett fel, och då har inget annat hunnit starta.
- **`main` fortsätter gå** fast metoden tar slut. Tjänstens och serverns
  trådar håller programmet vid liv. Använd därför inte `try (...)` runt appen
  i `main`: den skulle stängas direkt.
- **Fel i inställningarna:** fånga `IllegalArgumentException` i `main`, skriv
  texten på `System.err` och avsluta med `System.exit(1)`. Slutkoden 1 säger
  till den som startade programmet att det gick fel.

`TheProgram` startar din `main` som ett eget program, mot ett påhittat Home
Assistant på din dator. Går det fel står det programmet skrev i testets svar.

## Kör det på riktigt

```text
export HA_URL=http://adressen-till-home-assistant:8123
export HA_CIRCUIT=Huset
read -rs HA_TOKEN && export HA_TOKEN
./gradlew run
```

`read -rs` tar emot token utan att visa den och utan att den hamnar i
terminalens historik. Skriv den aldrig i en fil i det här projektet: det
ligger på GitHub.

Öppna sedan `http://127.0.0.1:8090/api/v1/shadow`. Avsluta med Ctrl+C.

Tjänsten `get_shadow_cycle` är utlagd i Home Assistant sedan 2026-12-29, så
svaret ska bli `"status":"fresh"`. Samma program går på sodalenservern som
tjänsten `sodalen-skugga`.
