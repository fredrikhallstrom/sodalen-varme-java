# Steg 20: Regulatorn – hela cykeln, sluten slinga och persistens

> **Originalet:** [`controller.py`](controller.py), `HeatingController.step`.
> De anropade delarna är byggda steg för steg i 12–19. Nu binds de ihop till
> en hel cykel och till tillstånd som kan överleva en omstart.

## Metod

Metoden ligger i `se.sodalen.heating.house.HeatingController`.

```java
ControlOutput step(ControlInputs inputs)
```

Inga nya fält behövs. Använd befintliga metoder och typer; håll ordningen i
Pythonens `step`, eftersom senare delar använder värden och tillstånd som
tidigare delar just uppdaterat.

## Ordning

1. Skapa ett nytt `ControlOutput` och sätt det som cykelns utdata. Begränsa
   faktisk tid till 24 timmar och PID-tiden till fyra cykler.
2. Uppdatera ute, inne och klockor. Låt även nivåregressionen blekna med
   faktisk tid.
3. Räkna ut efterfrågan, kurvans tillopp, rumskorrigering,
   override-korrigering och deltats korrigering.
4. Uppdatera husmodellen; välj nödläge eller vanligt driftläge och
   förutseende avstängning. Kör radiatorvakten, värmekällan och den inre
   ventilslingan.
5. Kör inlärarna i Pythonens ordning och bara i värmeläge. I övriga lägen ska
   de få rätt stopporsak. Uppdatera kurvtabellen och låt dess anpassning styra.
6. Uppdatera ventilkarta och kommando. Fyll i samtliga cykelresultat i
   `ControlOutput`, inklusive failsafe-flöde, diagnostik och orsak.
7. Bevara `LearnedState` mellan cykler. En sparad state som återställs och
   fortsätter ska ge samma svar som en regulator som inte startades om.

## Tester

Kör vanliga tester utan Pythonjämförelser medan implementationen växer:

```text
./gradlew utanPython -Psteg=20 --tests 'se.sodalen.heating.house.ControllerCycleTest'
```

Kör därefter alla steg och Pythonfacit:

```text
./gradlew test -Psteg=20
```

`sameRun` kör 40 påhittade kretsar 50 cykler var, med inlärning, tabell,
sotning, nödkörning, tappade givare och omstarter på vägen (`runs.csv` och
`run_cycles.csv`). Felet säger körning, cykel och fält. Rätta den första
cykeln som skiljer sig: resten följer ofta av den.

`SameAsPython` jämför hela cykelresultat och ett återupptaget förlopp med
facit från den aktuella Pythonkoden. Facit genereras med
`python3 verktyg/facit.py <sökväg-till-heating/>`.
