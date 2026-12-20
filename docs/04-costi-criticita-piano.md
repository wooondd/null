# 04 — Costi, criticità e piano di sviluppo

## 1. Criticità prevedibili (ordinate per impatto)

| # | Criticità | Impatto | Mitigazione |
|---|---|---|---|
| 1 | **Convenzioni con comuni/gestori** | Bloccante per i pagamenti reali | Partire da 1–2 città pilota o da un aggregatore accreditato; modalità "assistente" dove non c'è convenzione. |
| 2 | **Commissioni su micropagamenti** | Una sosta da € 1,50 con commissione carta tipica (es. listino Stripe per carte UE standard: 1,5% + € 0,25 — da verificare al momento del contratto) costa ~€ 0,27 = **18%** | Aggregazione degli addebiti (pre-autorizzazione + cattura unica, addebito cumulativo periodico con mandato), oppure fee di servizio trasparente. Un borsellino prepagato implica normativa sulla moneta elettronica: valutare con legale. |
| 3 | Modello di incasso e PSD2 | Rischio regolatorio | Parere legale: incasso per conto del gestore (esenzione agente commerciale) vs marketplace del PSP (es. Stripe Connect) vs incasso diretto del gestore. |
| 4 | Dati delle zone | Errori → multe o addebiti ingiusti | Solo zone `OPERATOR_VERIFIED` per l'automatico; versioning; segnalazione errori dall'app. |
| 5 | Affidabilità in background | Sosta non avviata | Diagnostica attiva, notifica se l'app non riceve eventi da troppo tempo, guide specifiche per OEM Android. |
| 6 | Falsi positivi (bus, passeggero in auto altrui) | Addebito errato | Veicolo confermato solo con BT/CarPlay/Android Auto associati; altrimenti conferma utente. |
| 7 | Revisione App Store / Google Play | Ritardi di pubblicazione | Giustificazione chiara dell'uso della posizione in background, video dimostrativo, informativa. |
| 8 | Responsabilità per multe da malfunzionamento | Reputazionale e legale | Termini di servizio chiari, log di audit per contestazioni, politica di rimborso. |

## 2. Stima dei costi (ordini di grandezza, da raffinare)

### Sviluppo (team: 2 mobile, 1 KMP/backend, 1 backend/devops, 1 UX/UI, QA, PM; consulenze legali e privacy)
| Fase | Durata indicativa | Note |
|---|---|---|
| 1 Analisi e progettazione | 4–6 settimane | Include DPIA preliminare e parere legale sui pagamenti. |
| 2 MVP (pagamenti simulati) | 3–4 mesi | Pilota con utenti interni. |
| 3 Integrazione reale | 3–6 mesi | Dipende interamente dai tempi dei gestori. |
| 4 Affidabilità | 2–3 mesi (in parte parallela) | Test su strada in più città e dispositivi. |
| 5 Distribuzione | 1 mese + continuo | |

### Costi ricorrenti (stime da verificare con preventivi)
- Infrastruttura cloud UE per i primi 10–50k utenti: centinaia di €/mese, crescita lineare.
- Account sviluppatore: Apple (99 USD/anno), Google Play (25 USD una tantum).
- Commissioni PSP: per transazione (vedi criticità 2).
- Tile mappe self-hosted: storage + CDN (contenuto).
- Manutenzione dati zone: costo umano significativo (ogni comune cambia tariffe e confini).
- Parco dispositivi di test (iOS e Android di più produttori).
- Assicurazione RC professionale, DPO, consulenza legale.

## 3. Piano di sviluppo

### Fase 1 — Analisi e progettazione ✅ (questo repository: `docs/`)

### Fase 2 — MVP
| Modulo | Stato |
|---|---|
| M1 Core di dominio KMP: geo, zone, tariffe, festività | ✅ implementato + test |
| M2 Core: fusione segnali (rilevamento sosta/rientro) | ✅ implementato + test |
| M3 Core: macchina a stati sosta + politica di sicurezza + gateway gestore **simulato** | ✅ implementato + test |
| M4 Persistenza eventi + outbox transazionale (SQLDelight), runtime, recupero dopo crash, pagamento simulato | ✅ implementato + test (driver JVM; driver SQLCipher nei moduli app) |
| M5 App Android: adattatori sensori, servizio in primo piano, SQLCipher, notifiche, UI Compose | ✅ compila + lint pulito; da provare su dispositivo (vedi `06-app-android.md`) |
| M6 App iOS: adattatori CoreLocation/CoreMotion/CarPlay, UI SwiftUI, Live Activity | da fare (richiede macOS/Xcode) |
| M7 Backend Ktor: auth, sessioni, zone, pagamenti simulati | ✅ implementato + 26 test d'integrazione su PostgreSQL/PostGIS (vedi `07-backend.md`) |
| M7b Client backend nel core condiviso + collegamento nell'app (simulazione sul telefono o server di sviluppo) | ✅ implementato + test end-to-end dispositivo↔server |
| Alpha 0.3.x: parcheggi reali OpenStreetMap, parcheggio sempre segnalato, diario rilevamento, UI a mappa, mappa 3D (0.3.1) | ✅ compila + test + screenshot; da provare su dispositivo |
| M8 Notifiche push e diagnostica di salute | da fare |

### Fase 3 — Integrazione reale
Adattatore per il primo gestore convenzionato, Stripe in modalità test → live, riconciliazione.

### Fase 4 — Affidabilità
Banco di prova con tracce sensori registrate (replay deterministico nel core KMP), test GPS
degradato, airplane mode, kill dell'app, riavvio, doppio invio, penetration test esterno.

### Fase 5 — Distribuzione
Beta (TestFlight, Play internal testing), rilascio progressivo per città, monitoraggio errori,
supporto clienti con accesso ai log di audit della sessione (senza tracce di percorso).
