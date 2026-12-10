# 07 — Backend (M7)

Servizio Kotlin/Ktor che rende **autorevoli lato server** le soste avviate dai dispositivi:
autentica gli utenti, custodisce veicoli e limiti di spesa, distribuisce i pacchetti zone firmati,
inoltra avvio/estensione/stop al gestore e gestisce pre-autorizzazione e addebito.

> **Gestori e PSP sono simulati** (`SIMULATION=true`). Il server rifiuta di avviarsi con
> `PRODUCTION=true` finché la simulazione, l'accesso di sviluppo o la chiave di firma mancante sono attivi.
> Nessuna integrazione reale con gestori italiani o con un PSP è presente (vedi `05`, L7).

## Stack

| Componente | Scelta |
|---|---|
| HTTP | Ktor 3 (Netty), JSON kotlinx.serialization |
| Database | PostgreSQL 16 + PostGIS 3.4, JDBC + HikariCP, migrazioni Flyway |
| Dominio | modulo `:shared` (stesse classi di zone, tariffe e gestore usate dal telefono) |
| Autenticazione | OIDC (Sign in with Apple / Google) verificato via JWKS → token di accesso HS256 (10 min) + refresh ruotato (60 gg) |
| Crittografia | AES-256-GCM per le targhe + HMAC per l'unicità; Ed25519 per i pacchetti zone |

Prerequisito: un amministratore del database esegue `CREATE EXTENSION postgis` (la migrazione non
richiede privilegi di superutente). Configurazione: `backend/.env.example`.

## API

| Metodo | Percorso | Note |
|---|---|---|
| GET | `/health` | |
| POST | `/v1/auth/login` | `{idToken}` OIDC → coppia di token. Limite 20/min |
| POST | `/v1/auth/refresh` | rotazione; il riuso di un token già usato revoca l'intera famiglia |
| POST | `/v1/auth/logout` | revoca tutti i refresh token dell'utente |
| GET | `/v1/zones/packs`, `/v1/zones/packs/{id}`, `/v1/zones/signing-key` | pubblici, **nessuna posizione inviata**: il dispositivo sceglie i pacchetti dal riquadro |
| POST | `/v1/admin/zones/packs` | importazione (token amministrativo); geometrie validate con PostGIS |
| GET/DELETE | `/v1/me` | profilo; cancellazione account (rifiutata con soste aperte) |
| PUT | `/v1/me/policy`, `/v1/me/payment-method`, `/v1/me/push-token` | limiti durata/spesa, metodo (solo `sim_…`), token push |
| POST/DELETE | `/v1/me/vehicles[/{id}]` | targa normalizzata e cifrata |
| GET | `/v1/sessions`, `/v1/sessions/{id}` | storico e dettaglio |
| POST | `/v1/sessions/start`, `/{id}/extend`, `/{id}/stop` | **idempotenti** (`idempotencyKey`); risposta `Confirmed` / `Rejected` / `Unknown` |
| GET | `/v1/sessions/{id}/status` | riconciliazione per il dispositivo: 404 = mai partita, 503 + `Retry-After` = esito ancora ignoto |
| POST | `/v1/sessions/{id}/capture` | addebito finale |

## Garanzie (e regole del progetto che le richiedono)

| Garanzia | Come |
|---|---|
| Mai "attiva" senza conferma del gestore | Stato `ACTIVE` scritto solo dopo `Confirmed`; un timeout porta a `UNCERTAIN`, risolto interrogando il gestore |
| Nessun addebito doppio | Chiave di idempotenza per utente (stessa chiave + corpo diverso → 422; in corso → 409); chiavi derivate dall'ID sosta verso gestore e PSP; vincolo `UNIQUE(session_id, kind)` sui pagamenti |
| Nessun pagamento senza autorizzazione | Avvio rifiutato senza metodo di pagamento; pre-autorizzazione pari al tetto di spesa scelto dall'utente prima di contattare il gestore |
| Addebito mai superiore all'autorizzato | `capture = min(importo del gestore, autorizzato)`; l'importo inviato dal client è ignorato e una discrepanza viene registrata |
| Una sola sosta per veicolo | Indice univoco parziale sulle soste aperte |
| Posizione coerente con la zona | `ST_DWithin` tra punto di sosta e poligono, tolleranza = accuratezza dichiarata (max 50 m) |
| Stop solo in condizioni verificate | Stop clampato tra inizio e ora attuale; stop di sicurezza **solo** oltre durata massima + 15 min di tolleranza, con notifica |
| Pre-autorizzazioni non lasciate appese | Annullamento automatico per le soste fallite dopo 30 min |
| Errori visibili | Ogni esito è restituito tale e quale; registro di audit per ogni transizione |

## Riconciliatore

Ogni minuto (`Reconciler.runOnce`): risolve le soste incerte più vecchie di 1 minuto; applica lo
stop di sicurezza; addebita le soste chiuse da più di 30 minuti per cui il dispositivo non ha
chiesto l'addebito; annulla le pre-autorizzazioni orfane; cancella il punto di sosta delle soste
chiuse oltre il periodo di conservazione (proposta 13 mesi, da validare con il DPO).

## Privacy

- Targa cifrata (AES-GCM) e indicizzata con HMAC: mai in chiaro nel database né nei log.
- I log contengono solo metodo, percorso, stato e ID richiesta; nessun corpo, posizione o token.
- Cancellazione account: elimina utente, veicoli e token; le soste restano anonimizzate (obblighi contabili).
- Il catalogo zone si scarica senza inviare la posizione.

## Client nel dispositivo (M7b)

Il client è nel core condiviso (`shared/.../remote`), quindi identico su Android e iOS:
- `BackendClient`: accesso, rinnovo serializzato dei token (un riuso revocherebbe la famiglia), un solo nuovo tentativo dopo 401;
- `BackendAccount`: replica sul server limiti, metodo di pagamento e veicoli scelti sul telefono;
- `BackendOperatorGateway` / `BackendPaymentProcessor`: il runtime della sosta parla al server come a un gestore.
  Un errore del server prima dell'avvio → *Rifiutata*; 409, 5xx o rete assente → *Sconosciuta*
  (riconciliata con `/status`), mai un successo presunto.

Il contratto HTTP (`shared/.../api/ApiContract.kt`) è lo stesso per server e app.

## Test

`./gradlew :backend:test` — 30 test di integrazione con server Ktor in memoria contro un vero
PostgreSQL/PostGIS (variabili `TEST_DATABASE_URL`, `TEST_DATABASE_USER`, `TEST_DATABASE_PASSWORD`;
la CI usa l'immagine `postgis/postgis:16-3.4`). Coprono: accesso, scadenza, rotazione e furto dei
refresh token, verifica OIDC con chiavi RSA; importazione e firma dei pacchetti, poligoni invalidi;
veicoli cifrati e isolamento tra utenti; avvio confermato, ripetizioni idempotenti, posizione fuori
zona, sosta doppia, carta rifiutata, assenza di metodo di pagamento; stop, importo del gestore,
addebito unico; estensione oltre i limiti; risposta del gestore persa e riconciliazione; stop di
sicurezza e addebito automatico; cancellazione dell'account. Quattro test end-to-end eseguono il
runtime del dispositivo (database locale, outbox, client HTTP) contro il server: sosta completa con
addebito unico, rifiuto senza metodo di pagamento, risposta persa all'avvio, rete assente.

## Limiti noti

Vedi `05`, L13–L15: riconciliatore e limiti di frequenza per istanza, push solo nel log, accesso
dell'app solo con identità di sviluppo.
