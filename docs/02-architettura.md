# 02 — Architettura e stack tecnologico

## 1. Principi architetturali

1. **Il dispositivo decide, il server certifica.** Il rilevamento del parcheggio avviene on-device
   (privacy, funzionamento offline). Lo stato "sosta attiva" esiste solo se il gestore l'ha confermata
   via backend.
2. **Una sola logica di dominio.** Macchine a stati, motore tariffario, fusione dei segnali e
   politiche di sicurezza sono scritti una volta in **Kotlin Multiplatform** (`:shared`) ed eseguiti
   identici su iOS, Android e backend. Eliminiamo la divergenza tra piattaforme, che è la prima causa
   di errori in un sistema di questo tipo.
3. **Event sourcing locale + outbox.** Ogni transizione è un evento persistito prima di essere
   eseguito; dopo un kill/riavvio l'app ricostruisce lo stato e riprende le operazioni pendenti.
4. **Idempotenza ovunque.** Ogni sessione ha un UUID generato sul dispositivo; ogni comando verso
   server, gestore e provider di pagamento porta una chiave di idempotenza derivata.
5. **Capacità del gestore dichiarate, non presunte.** Ogni gestore espone un `OperatorCapabilities`
   (preautorizzazione, stop-and-go, estensione, durata minima…) e la logica si adatta.
6. **Fail-visible.** Ogni incertezza produce una notifica all'utente; nessuno stato ottimistico.

## 2. Vista d'insieme

```mermaid
flowchart LR
  subgraph Device["Dispositivo (iOS / Android)"]
    UI["UI nativa\nSwiftUI / Jetpack Compose"]
    SENS["Adattatori sensori\nCoreLocation · CoreMotion · CarPlay\nFused Location · Activity Recognition\nCompanionDevice · CarConnection"]
    CORE["Core KMP (:shared)\nfusione segnali · zone matching\nmacchina a stati sosta · tariffe\npolitiche di sicurezza"]
    STORE["Storage cifrato\nSQLDelight + SQLCipher\nKeychain / Keystore"]
    OUTBOX["Outbox comandi\n(idempotenti, con retry)"]
    SENS --> CORE --> STORE
    CORE --> OUTBOX
    UI <--> CORE
  end

  subgraph Backend["Backend (UE)"]
    API["API Gateway\nKtor · OAuth2/OIDC · mTLS pinning"]
    SES["Session Service\n(stato autorevole)"]
    ZON["Zone Service\nPostGIS · versioning"]
    PAY["Payment Service\nStripe/Adyen · ledger"]
    OPS["Operator Adapters\nun adattatore per gestore"]
    REC["Reconciler\njob periodici"]
    NOTI["Notification Service\nAPNs · FCM"]
    DB[("PostgreSQL + PostGIS\ncifratura at-rest")]
    API --> SES & ZON & PAY
    SES --> OPS
    SES --> PAY
    REC --> SES & OPS & PAY
    SES --> NOTI
    SES & ZON & PAY --> DB
  end

  OUTBOX -- HTTPS/TLS 1.3 --> API
  OPS -- API B2B in convenzione --> GEST["Gestori sosta / Comuni"]
  PAY --> PSP["Payment Service Provider"]
  NOTI --> DeviceP["Push"]
  ZON -. pacchetti zone firmati .-> Device
```

## 3. Stack consigliato e motivazioni

| Area | Scelta | Perché (e alternative scartate) |
|---|---|---|
| App iOS | **Swift + SwiftUI**, iOS 16+ | Accesso nativo completo a CoreLocation, CoreMotion, CarPlay, App Intents, Live Activities. Flutter/React Native aggiungono uno strato tra noi e le API di background più delicate: scartati per affidabilità. |
| App Android | **Kotlin + Jetpack Compose**, Android 10+ (API 29) | Foreground service, WorkManager, CompanionDeviceManager e Activity Recognition sono API native. |
| Logica condivisa | **Kotlin Multiplatform** (`:shared`) | Esportato come framework Swift su iOS, libreria su Android, JAR sul backend. Una sola suite di test per la logica critica. |
| Storage locale | **SQLDelight** (KMP) + **SQLCipher**; chiavi in Keychain (iOS) / Android Keystore | Persistenza transazionale degli eventi e dell'outbox, cifrata. |
| Mappe | **MapLibre Native** + tile vettoriali self-hosted (OpenMapTiles/Protomaps) | Evita di inviare la posizione dell'utente a fornitori di mappe terzi. MapKit/Google Maps come alternativa se si accetta il trade-off. |
| Backend | **Kotlin + Ktor** su JVM 21 | Riuso diretto del dominio KMP (stessa macchina a stati lato server). |
| Database | **PostgreSQL 16 + PostGIS** | Query geospaziali (`ST_Contains`, `ST_DWithin`) per le zone, transazioni ACID per ledger e sessioni. |
| Code / job | Outbox transazionale su Postgres + worker; eventualmente **NATS JetStream** o SQS in scala | Consegna almeno-una-volta + idempotenza = esattamente-una-volta effettivo. |
| Pagamenti | **Stripe** (alternativa **Adyen**) | Tokenizzazione, Apple Pay/Google Pay, SCA PSD2, SetupIntent per pagamenti off-session autorizzati, autorizzazioni con cattura manuale, chiavi di idempotenza native. Il PCI-DSS resta in capo al PSP (SAQ A). |
| Notifiche | **APNs** diretto + **FCM**; iOS Live Activities per la sosta attiva | Notifiche time-sensitive per anomalie. |
| Autenticazione | OIDC: Sign in with Apple, Google, passkey (WebAuthn); access token 10 min + refresh token ruotato, legato al dispositivo | Niente password da custodire. |
| Osservabilità | OpenTelemetry + Sentry (con scrubbing PII e senza coordinate) | Diagnostica dei fallimenti di background senza tracciare l'utente. |
| Infrastruttura | Cloud in regione UE (es. eu-south-1 Milano / europe-west8 Milano), Kubernetes o servizi gestiti, Terraform | Residenza dati UE (GDPR). |
| CI/CD | GitHub Actions; build iOS su runner macOS; Fastlane | |

## 4. Moduli

### Core condiviso (`:shared`) — implementato in questo repository
| Package | Responsabilità |
|---|---|
| `geo` | Coordinate, distanze, punto-in-poligono, matching zona *consapevole dell'accuratezza GPS*. |
| `zone` | Modello zone, tariffe, fasce orarie, festività (nazionali + patrono), durata massima. |
| `tariff` | Calcolo dell'importo maturato e della prima frazione (30 min). |
| `detection` | Fusione segnali: guida → sosta candidata → discesa → rientro. Filtra semafori/code. |
| `session` | Macchina a stati della sosta, invarianti (mai "attiva" senza conferma gestore). |
| `safety` | Politica per sessioni senza risposta (limite massimo di spesa/durata). |
| `operator` | Interfaccia gestore + capacità; implementazione **simulata** (solo MVP, etichettata). |

### App mobili
- **Adattatori sensori**: traducono eventi OS in `DetectionSignal` del core.
- **Session runtime**: esegue i comandi emessi dalla macchina a stati (chiamate API, notifiche).
- **Recovery**: all'avvio (incluso rilancio da evento di background) rilegge eventi e outbox.
- **UI**: le 14 schermate richieste (vedi `03-flussi-e-stati.md`).

### Backend
- **Session Service**: stato autorevole. API: `POST /sessions` (idempotente su `sessionId`),
  `POST /sessions/{id}/extend`, `POST /sessions/{id}/stop`, `GET /sessions/{id}`.
- **Operator Adapters**: un adattatore per gestore convenzionato, dietro `ParkingOperatorGateway`.
- **Payment Service**: ledger a partita doppia, mapping sessione ↔ PaymentIntent, rimborsi.
- **Reconciler**: ogni N minuti confronta sessioni locali/server/gestore/PSP e apre anomalie.
- **Zone Service**: import, validazione e firma di pacchetti zone per città (scaricati dall'app;
  il matching avviene sul dispositivo, così il server non riceve la posizione per decidere).

## 5. Integrazioni necessarie

| Integrazione | Stato | Note |
|---|---|---|
| Gestori sosta / comuni | **[DA NEGOZIARE]** | Requisiti minimi da chiedere: avvio/estensione/stop sosta per targa e zona, conferma sincrona con ID transazione gestore, interrogazione stato, webhook, tariffe in formato macchina, ambiente sandbox. |
| PSP (Stripe/Adyen) | Disponibile [VERIFICATO] | Contratto merchant; modello di incasso da validare legalmente. |
| APNs / FCM | Disponibile [VERIFICATO] | |
| Apple CarPlay | Rilevamento connessione: sì. App CarPlay di categoria *Parking* richiede **entitlement Apple** su richiesta. | |
| Android Auto | `CarConnection` [VERIFICATO]; app di categoria parking richiede approvazione Google Play. | |
| Calendario festività | Calcolo locale (festività nazionali, Pasqua/Pasquetta) + patrono per comune in dati zona | |
| Dati TPL (GTFS) | Opzionale, per escludere viaggi in bus/tram | Open data delle aziende di trasporto. |

## 6. Sicurezza

- TLS 1.3, certificate pinning (chiave pubblica, con pin di backup).
- App Attest (iOS) / Play Integrity (Android) per legare le richieste ad app genuine.
- Token di pagamento solo lato PSP; l'app conserva al più `last4`/brand per la UI.
- Nessun segreto nel binario; configurazione remota firmata.
- Database cifrato at-rest (KMS); colonne sensibili (targa) cifrate applicativamente.
- Rate limiting, audit log immutabile delle operazioni di pagamento.
- Threat model STRIDE da mantenere aggiornato (`docs/security/` in Fase 4).

## 7. Privacy by design (GDPR)

| Dato | Dove | Conservazione |
|---|---|---|
| Traccia GPS di guida | Solo in RAM / buffer circolare locale | Scartata a fine viaggio (max ~15 min di buffer) |
| Posizione di sosta (punto + accuratezza) | Dispositivo + server | Durata della sosta + obblighi fiscali/contestazioni (proposta: 13 mesi, da validare con DPO) |
| Targa | Server cifrato, inviata al gestore | Finché il veicolo è registrato |
| Dati di pagamento | Solo PSP | Secondo PSP |
| Telemetria tecnica | Server, senza coordinate | 30 giorni |

- Basi giuridiche: esecuzione del contratto (sosta e pagamento) + **consenso esplicito e revocabile**
  per il monitoraggio automatico in background (funzione separabile: senza consenso, l'app funziona
  in modalità manuale).
- Interruttore "Pausa monitoraggio" sempre visibile; cancellazione account con cancellazione dati
  (salvo obblighi di legge sui documenti fiscali, che vengono separati e minimizzati).
- DPIA obbligatoria prima del lancio (monitoraggio sistematico della posizione).
