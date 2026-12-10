# 03 — Flussi operativi e diagrammi di stato

I nomi degli stati coincidono con quelli del codice in `shared/` (`DetectionPhase`, `SessionState`).

## 1. Flusso completo dell'applicazione

```mermaid
flowchart TD
  A[Installazione] --> B[Onboarding: cosa fa e cosa NON fa l'app]
  B --> C[Registrazione: Apple / Google / passkey]
  C --> D[Veicolo: targa, tipo auto/moto, associazione BT / CarPlay / Android Auto]
  D --> E[Pagamento: carta / Apple Pay / Google Pay → SetupIntent con mandato per addebiti automatici]
  E --> F{Consenso monitoraggio automatico?}
  F -- No --> M[Modalità manuale: avvio sosta da pulsante]
  F -- Sì --> G[Permesso posizione 'Sempre' + attività fisica + notifiche]
  G --> H[Dashboard: monitoraggio attivo]
  H --> I[Guida rilevata]
  I --> J[Sosta candidata → utente sceso]
  J --> K{Zona a pagamento certa?}
  K -- Fuori zona --> H
  K -- Incerta --> L[Notifica: 'Sei in zona blu X?' → conferma utente]
  K -- Certa e orario a pagamento --> N[Richiesta avvio al gestore]
  L -- Conferma --> N
  L -- Nessuna risposta --> L2[Promemoria + nessun addebito]
  N -- Confermata dal gestore --> O[Notifica SOSTA ATTIVA]
  N -- Rifiutata --> P[Notifica ERRORE: avvia manualmente / parcometro]
  N -- Timeout / offline --> Q[Notifica STATO INCERTO + riconciliazione]
  O --> R[Monitoraggio rientro]
  R --> S[Rientro probabile → schermata 'La tua sosta è terminata?']
  S -- Conferma --> T[Stop al gestore → conguaglio → ricevuta]
  S -- Prolunga --> O
  S -- Nessuna risposta --> U[Politica di sicurezza configurabile]
```

## 2. Pipeline di rilevamento (on-device)

```mermaid
stateDiagram-v2
  [*] --> IDLE
  IDLE --> DRIVING: evidenza veicolo (attività 'in veicolo' + velocità > 15 km/h\noppure BT auto/CarPlay/Android Auto connesso)
  DRIVING --> STOPPED_IN_TRAFFIC: velocità ≈ 0, ancora 'in veicolo'
  STOPPED_IN_TRAFFIC --> DRIVING: ripartenza
  STOPPED_IN_TRAFFIC --> PARKED_CANDIDATE: segnale di spegnimento\n(disconnessione BT/CarPlay)\noppure fermo > 3 min
  DRIVING --> PARKED_CANDIDATE: disconnessione BT/CarPlay
  PARKED_CANDIDATE --> DRIVING: ripartenza veicolo
  PARKED_CANDIDATE --> USER_LEFT_VEHICLE: camminata confermata\n+ distanza > 25 m dal punto di sosta
  USER_LEFT_VEHICLE --> AWAY: evento ParkingDetected emesso
  AWAY --> RETURN_SUSPECTED: utente entro 30 m dal veicolo\noppure riconnessione BT/CarPlay
  RETURN_SUSPECTED --> AWAY: si allontana di nuovo (passaggio vicino all'auto)
  RETURN_SUSPECTED --> RETURN_CONFIRMED: veicolo in movimento\noppure BT/CarPlay riconnesso\noppure vicino > 2 min
  RETURN_CONFIRMED --> DRIVING: evento ReturnDetected emesso
```

**Anti-falso-positivo semaforo/coda:** `STOPPED_IN_TRAFFIC` non porta mai ad avviare una sosta da
solo. Serve (a) un segnale di spegnimento (disconnessione del veicolo) **oppure** fermo prolungato, e
(b) **in ogni caso** la conferma che l'utente si è allontanato a piedi dal punto di sosta.

**Anti-falso-positivo "passo vicino alla macchina":** il rientro è *sospetto* in prossimità, ma
diventa *confermato* solo con un segnale di veicolo (movimento/BT) o con permanenza prolungata.
Anche confermato, il rientro **apre solo la schermata di riepilogo**: non chiude la sosta.

## 3. Macchina a stati della sosta (autorevole)

```mermaid
stateDiagram-v2
  [*] --> DETECTED
  DETECTED --> AWAITING_USER_CONFIRMATION: zona incerta / segnali deboli / veicolo non certo
  DETECTED --> STARTING: zona certa + mandato di pagamento valido
  DETECTED --> DISCARDED: fuori zona o fuori orario a pagamento
  AWAITING_USER_CONFIRMATION --> STARTING: utente conferma
  AWAITING_USER_CONFIRMATION --> DISCARDED: utente rifiuta / scade
  STARTING --> ACTIVE: CONFERMA DEL GESTORE (unico ingresso in ACTIVE)
  STARTING --> START_FAILED: rifiuto del gestore / pagamento rifiutato
  STARTING --> START_UNCERTAIN: timeout / rete assente
  START_UNCERTAIN --> ACTIVE: riconciliazione: gestore conferma
  START_UNCERTAIN --> START_FAILED: riconciliazione: sessione inesistente
  START_FAILED --> STARTING: utente riprova (nuovo tentativo, stessa sessione)
  ACTIVE --> EXTENDING: rinnovo frazione / prolunga
  EXTENDING --> ACTIVE: gestore conferma
  EXTENDING --> ACTIVE_EXTENSION_FAILED: rifiuto / timeout
  ACTIVE_EXTENSION_FAILED --> EXTENDING: retry
  ACTIVE --> END_PROMPTED: rientro rilevato
  END_PROMPTED --> ACTIVE: utente prolunga
  END_PROMPTED --> STOPPING: utente conferma
  ACTIVE --> STOPPING: stop manuale / fine orario a pagamento / limite di sicurezza
  END_PROMPTED --> STOPPING: limite di sicurezza
  STOPPING --> STOPPED: gestore conferma lo stop
  STOPPING --> STOP_UNCERTAIN: timeout / rete assente
  STOP_UNCERTAIN --> STOPPED: riconciliazione
  STOPPED --> SETTLED: conguaglio pagamento completato
  STOPPED --> SETTLEMENT_FAILED: pagamento fallito → recupero crediti/notifica
  DISCARDED --> [*]
  SETTLED --> [*]
```

### Invarianti (verificati da test automatici)
1. `ACTIVE` è raggiungibile solo dall'evento `OperatorConfirmedStart` con ID transazione del gestore.
2. Ogni sessione ha un `SessionId` (UUID v4) immutabile; ogni comando al gestore/PSP usa la chiave
   di idempotenza `"{sessionId}:{comando}:{n}"`.
3. Uno stato "incerto" genera sempre una notifica all'utente con azione manuale.
4. Nessuna transizione verso `STOPPING` senza conferma utente, salvo: fine dell'orario a pagamento
   (nessun rischio di multa), limite di sicurezza configurato dall'utente.
5. L'importo addebitato non supera mai il tetto autorizzato.

## 4. Gestione della prima frazione e degli addebiti

Il comportamento dipende da `OperatorCapabilities`:

| Capacità gestore | Strategia |
|---|---|
| `OPEN_ENDED` (start/stop, paghi il tempo effettivo) | Avvio sosta + **preautorizzazione** sul PSP pari al tetto di sicurezza; cattura dell'effettivo allo stop (conguaglio). |
| `FIXED_DURATION` + `EXTENSION` | Acquisto prima frazione da 30 min; rinnovo automatico di 30 min **prima della scadenza** (margine configurabile, default 5 min) finché l'utente non ha confermato la fine, entro il tetto. Eventuale rimborso della frazione inutilizzata se il gestore lo permette. |
| `FIXED_DURATION` senza estensione | Nessun avvio automatico. Notifica con richiesta di durata all'utente. |

## 5. Politica per l'utente che non risponde (configurabile)

| Parametro | Default proposto |
|---|---|
| Promemoria dopo la richiesta di fine sosta | 10, 30, 60 min |
| Durata massima automatica | min(durata massima della zona, 4 h) |
| Spesa massima automatica per sosta | € 10 |
| Alla fine dell'orario a pagamento della zona | Stop automatico (non serve pagare oltre) |
| Al raggiungimento di un tetto | Stop + notifica urgente "Sosta terminata per limite di sicurezza: il veicolo è ancora in sosta?" |

Il tetto protegge da addebiti illimitati; il trade-off (possibile multa se l'auto resta oltre il
tetto) è esplicitato all'utente in fase di configurazione.

## 6. Recupero dopo interruzioni

| Evento | Comportamento |
|---|---|
| App terminata dall'OS | Rilancio da evento di posizione/geofence/push; rilettura eventi persistiti; esecuzione outbox. |
| Riavvio telefono | Come sopra + re-registrazione geofence + push silenziosa dal server se sessione aperta. |
| Rete assente | Comandi in outbox con retry esponenziale; stato `*_UNCERTAIN` + notifica immediata. |
| GPS impreciso | Accuratezza > soglia → `AWAITING_USER_CONFIRMATION`, mai avvio automatico. |
| Sessione aperta da > tetto | Il Reconciler server la chiude secondo policy e notifica. |
| Doppio rilevamento | Una sola sessione aperta per veicolo; secondo rilevamento ignorato. |

### Implementazione del recupero (modulo M4)

- **Outbox transazionale**: nuovo stato, evento nel giornale e comandi da eseguire sono scritti
  nella stessa transazione SQLite. Un comando è marcato eseguito nella stessa transazione in cui
  se ne applica l'esito: se l'app muore in mezzo, al riavvio viene rieseguito con la **stessa chiave
  di idempotenza** (nessuna sosta o addebito duplicato).
- **Ordine**: i comandi verso gestore e PSP di una sessione sono eseguiti in sequenza; le notifiche
  non sono mai bloccate da un comando in attesa di rete (l'utente viene avvisato anche offline).
- **Riconciliazione all'avvio**: le soste in `STARTING`, `STOPPING`, `EXTENDING` o in uno stato
  incerto senza comandi in coda ricevono una riconciliazione con il gestore.
- **Backoff**: 2 s, 4 s, 8 s… fino a 5 min per i tentativi in assenza di rete.
- **Tetto di spesa**: verificato con un anticipo pari all'intervallo di supervisione (default 5 min),
  così la sosta viene chiusa prima di superarlo.
- **Conservazione**: le soste concluse e il loro giornale vengono eliminati dopo il periodo di
  conservazione; la cancellazione account svuota l'intero database locale.

## 7. Schermate (Fase 2–3)

1. Onboarding · 2. Accesso · 3. Configurazione auto · 4. Pagamenti · 5. Permessi posizione ·
6. Dashboard · 7. Stato monitoraggio/diagnostica · 8. Sosta attiva · 9. Riepilogo e conferma ·
10. Storico soste · 11. Storico pagamenti · 12. Privacy · 13. Notifiche · 14. Veicoli.

La Dashboard mostra un **semaforo di salute** che aggrega: permesso posizione, attività fisica,
notifiche, ottimizzazione batteria (Android), consenso, mandato di pagamento, pacchetto zone
aggiornato, connettività. Verde solo se tutto è operativo; altrimenti il motivo e l'azione correttiva.
