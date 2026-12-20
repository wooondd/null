# Smart Parking — sosta automatica sulle strisce blu

App mobile (iOS + Android) che rileva automaticamente quando l'utente parcheggia in una zona a
pagamento, avvia la sosta tramite il gestore convenzionato e ne chiede la chiusura al rientro,
lasciando sempre all'utente il controllo su pagamenti e privacy.

> **Stato: Fase 1 completata, Fase 2 (MVP) in corso.** I pagamenti e i gestori sono **simulati**:
> nessuna integrazione reale con gestori italiani esiste finché non c'è un accordo commerciale.
> Vedi `docs/05-limitazioni-tecniche.md`.

## Documentazione (Fase 1)

| Documento | Contenuto |
|---|---|
| [01 — Analisi di fattibilità](docs/01-analisi-fattibilita.md) | Contesto normativo, gestori, limiti iOS/Android, distinzione mezzi |
| [02 — Architettura](docs/02-architettura.md) | Architettura, stack, moduli, integrazioni, sicurezza, GDPR |
| [03 — Flussi e stati](docs/03-flussi-e-stati.md) | Flusso app, pipeline di rilevamento, macchina a stati della sosta, recupero |
| [04 — Costi, criticità, piano](docs/04-costi-criticita-piano.md) | Rischi, stime, piano per fasi e stato dei moduli |
| [05 — Limitazioni tecniche](docs/05-limitazioni-tecniche.md) | Registro delle limitazioni note |
| [06 — App Android](docs/06-app-android.md) | Funzionamento in background, sicurezza, schermate, prova manuale |
| [07 — Backend](docs/07-backend.md) | API, garanzie su soste e pagamenti, riconciliatore, privacy, test |

## Struttura

```
shared/   Core di dominio Kotlin Multiplatform (iOS, Android, backend)
  geo/        coordinate, poligoni, distanze
  zone/       zone blu, tariffe, festività italiane, matching consapevole dell'accuratezza GPS
  tariff/     calcolo importi, prima frazione, finestre a pagamento
  detection/  fusione segnali: guida → sosta → discesa → rientro
  session/    macchina a stati della sosta + politica di avvio
  safety/     tetti di durata/spesa, rinnovi, promemoria
  operator/   interfaccia gestore + gestore SIMULATO
  payment/    interfaccia di addebito + pagamento SIMULATO
  osm/        importazione parcheggi a pagamento da OpenStreetMap (Overpass)
  persistence/ archivio SQLDelight: istantanee, giornale eventi, outbox
  runtime/    esecuzione dei comandi, ripetizioni, recupero dopo crash/riavvio
androidApp/ App Android (Kotlin, Jetpack Compose)
  monitoring/    sensori, servizio in primo piano, geofence, Bluetooth, WorkManager
  notifications/ notifiche e azioni rapide
  data/          impostazioni, zone (incluso download OpenStreetMap), diario rilevamento
  ui/            schermate Compose (mappa osmdroid, font Nunito)
backend/  Server Ktor + PostgreSQL/PostGIS: accesso, soste autorevoli, zone firmate, pagamenti (simulati)
docs/     progettazione
```

## Build e test

```bash
./gradlew :shared:jvmTest                 # test del core
./gradlew :androidApp:assembleDebug       # APK Android (richiede Android SDK, `sdk.dir` in local.properties)
./gradlew :androidApp:testDebugUnitTest   # test Android + screenshot delle schermate (Roborazzi)
./gradlew :backend:test                   # test del backend (richiede PostgreSQL + PostGIS, vedi docs/07)
./gradlew :backend:run                    # avvio locale (variabili in backend/.env.example)
```

Dati mappa e parcheggi © OpenStreetMap contributors (ODbL); tile vettoriali OpenFreeMap © OpenMapTiles; tile raster © CARTO; mappa 3D MapLibre (BSD); font Nunito (SIL OFL).

Il framework iOS si compila su macOS con `./gradlew :shared:linkDebugFrameworkIosSimulatorArm64 -PenableIos=true`.
