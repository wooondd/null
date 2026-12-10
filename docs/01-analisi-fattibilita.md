# 01 — Analisi di fattibilità tecnica

> Stato del documento: Fase 1 (analisi e progettazione). Tutte le affermazioni su API
> di terze parti sono marcate come **[VERIFICATO]** (API pubblica e documentata dei
> sistemi operativi o dei provider di pagamento) oppure **[DA VERIFICARE]** (richiede
> contatto commerciale / contratto: non esistono API pubbliche che possiamo citare).

## 1. Sintesi

| Obiettivo | Fattibile? | Note principali |
|---|---|---|
| Riconoscere viaggio in auto | **Sì, con confidenza probabilistica** | Activity Recognition iOS/Android distingue "in veicolo" ma **non** auto vs moto vs bus. Serve fusione con Bluetooth/CarPlay/Android Auto e pattern di guida. |
| Riconoscere parcheggio e discesa | **Sì** | Transizione "veicolo → a piedi" + disconnessione BT/CarPlay + stazionarietà + allontanamento dal punto di sosta. |
| Riconoscere strisce blu | **Parzialmente** | Non esiste un dataset nazionale unico delle zone blu. Va costruito per comune (open data, gestori, convenzioni). Precisione GPS urbana 5–30 m: serve verifica utente quando incerto. |
| Avvio automatico sosta con pagamento | **Solo tramite gestore/concessionario autorizzato** | In Italia la sosta su strisce blu è riscossa dal Comune o dal concessionario. Un'app terza può incassare solo se convenzionata (direttamente o tramite un aggregatore). **Senza contratto non si può avviare una sosta reale.** |
| Esecuzione senza aprire l'app | **Sì, con limiti di OS** | Richiede permesso "Sempre" per la posizione; iOS/Android possono sospendere o terminare l'app. Progettato per wake-up event-driven. |
| Rilevare il rientro all'auto | **Sì, probabilistico** | Avvicinamento + transizione "a piedi → veicolo" + riconnessione BT. Mai chiusura automatica senza conferma (salvo policy esplicita). |
| Privacy GDPR | **Sì** | Elaborazione on-device; al server si invia solo la posizione di sosta (non il percorso). |

**Conclusione:** il progetto è tecnicamente fattibile come prodotto *ibrido automatico + conferma*. La
componente critica **non è tecnologica ma contrattuale**: l'integrazione con i gestori della sosta.
L'MVP (Fase 2) è realizzabile interamente con simulazione dei pagamenti, chiaramente etichettata.

## 2. Il contesto italiano della sosta a pagamento

- La sosta su strisce blu è disciplinata dal Codice della Strada (art. 7) e da delibere comunali
  che fissano zone, orari, tariffe ed esenzioni. Ogni comune è un caso a sé.
- La riscossione può essere diretta (comune / società in house) o affidata in concessione.
- Il pagamento via app è possibile **solo** con app accreditate dal comune/concessionario: gli
  ausiliari del traffico verificano la sosta interrogando la piattaforma del gestore (tipicamente per
  targa). Una sosta "pagata" su un sistema non riconosciuto dal comune **non evita la sanzione**.
- Nel mercato italiano operano app di sosta multi-comune (ad es. EasyPark, MyCicero, Telepass,
  e altre) che hanno convenzioni con i singoli comuni. **[DA VERIFICARE]** Nessuna di esse, per
  quanto ci risulta, pubblica un'API aperta per terze parti che permetta di avviare soste: qualsiasi
  integrazione richiede un accordo B2B. Non presupponiamo l'esistenza di tali API.

### Strade di integrazione realistiche

1. **Convenzione diretta con i comuni/concessionari** → la nostra piattaforma diventa un canale di
   vendita della sosta accreditato. Richiede gare/convenzioni comune per comune, l'invio delle soste
   attive al sistema di controllo del comune (formato concordato) e flussi di rendicontazione.
2. **Partnership con un aggregatore già accreditato** → integriamo la loro API B2B (se offerta) e
   loro restano il soggetto riconosciuto dal comune. Time-to-market più rapido, margini minori.
3. **Modalità "assistente" senza integrazione** (fallback legale) → l'app rileva la sosta e
   *ricorda/apre* l'app ufficiale o il parcometro. Non paga e lo dichiara esplicitamente.

L'architettura prevede tutte e tre tramite un'interfaccia `ParkingOperatorGateway` con capacità
dichiarate per gestore (vedi `02-architettura.md`).

## 3. Fonti dati per le zone blu

| Fonte | Tipo | Affidabilità |
|---|---|---|
| Open data comunali (GeoJSON/Shapefile/KML) | Pubblici, dove esistono | Variabile, spesso non aggiornati |
| Delibere tariffarie comunali | Testo/PDF | Autorevoli, da digitalizzare a mano |
| Dati forniti dal gestore in convenzione | Contrattuali | Alta, è il riferimento legale |
| OpenStreetMap (`parking:lane`, `parking:condition`, zone `parking=street_side`) | Aperto (ODbL) | Copertura disomogenea; utile come base, non come fonte di verità |
| Standard APDS (Alliance for Parking Data Standards) / DATEX II Parking | Modelli dati | Usati come riferimento per il nostro schema, non come fonte |

Regola di progetto: una zona può avviare **automaticamente** un pagamento solo se proviene da una
fonte con livello `OPERATOR_VERIFIED`. Zone da fonti aperte servono solo per suggerimenti.

## 4. Limitazioni dei sistemi operativi (sintesi; dettaglio in `05-limitazioni-tecniche.md`)

### iOS [VERIFICATO]
- `CMMotionActivityManager`: classi `automotive`, `walking`, `running`, `cycling`, `stationary`,
  `unknown` con confidenza low/medium/high. **Nessuna** classe moto o trasporto pubblico.
- Esecuzione in background: Significant Location Change, Region Monitoring (max **20** regioni per
  app), Visit Monitoring, `CLLocationUpdate`/`CLBackgroundActivitySession` (iOS 17+), background
  location con indicatore blu. L'app può essere rilanciata dal sistema per eventi di posizione.
- L'accelerometro/giroscopio non sono campionabili in modo continuo in background; si usano i dati
  già classificati dal coprocessore di movimento (anche storici, via query).
- Bluetooth: un'app non riceve notifiche generiche di connessione dell'autoradio. Il cambio di
  route audio (incluso CarPlay) è osservabile solo mentre l'app è in esecuzione. Integrazione
  opzionale tramite **App Intents + automazioni Comandi** ("quando mi connetto a CarPlay/…")
  configurate dall'utente.
- Permesso "Sempre": iOS lo concede in due passaggi e mostra periodicamente promemoria all'utente.

### Android [VERIFICATO]
- Activity Recognition Transition API (Google Play Services): `IN_VEHICLE`, `ON_BICYCLE`,
  `ON_FOOT`, `WALKING`, `RUNNING`, `STILL`. Nessuna classe moto o trasporto pubblico.
- Geofencing API: max **100** geofence attivi per app.
- Posizione in background: permesso `ACCESS_BACKGROUND_LOCATION` (richiesto separatamente,
  dichiarazione e revisione su Google Play), Foreground Service di tipo `location` con notifica
  persistente durante la sosta attiva.
- Bluetooth del veicolo: `CompanionDeviceManager` con osservazione della presenza del dispositivo
  (Android 12+) per eventi di vicinanza/connessione anche in background.
- Android Auto: `CarConnection` (androidx.car.app) per sapere se il telefono è proiettato.
- Ottimizzazioni batteria dei produttori (Doze, App Standby, kill aggressivi di alcuni OEM) possono
  ritardare o bloccare eventi: obbligatorio un sistema di diagnostica e di fallback.

## 5. Distinzione dei mezzi di trasporto

| Mezzo | Segnale OS | Strategia |
|---|---|---|
| Automobile | "in veicolo" | Confermata con BT auto / CarPlay / Android Auto (alta confidenza) o con pattern (bassa confidenza → chiedere). |
| Moto | "in veicolo" (spesso) | Non distinguibile dall'OS. L'utente registra il veicolo come moto; le zone moto hanno regole proprie. |
| Bus/tram/metro | "in veicolo" | Euristiche: fermate frequenti su linee TPL (GTFS), assenza di BT auto. Se dubbio → nessun avvio automatico. |
| Bicicletta | "cycling" | Esclusa. |
| A piedi | "walking/on foot" | Usata per confermare discesa e rientro. |
| Fermo | "stationary/still" | Mai sufficiente da solo per avviare una sosta. |

**Principio:** in assenza di un segnale forte che il viaggio sia in *nostra* auto (BT/CarPlay/Android
Auto associati al veicolo registrato), l'app **non avvia pagamenti**: chiede conferma.

## 6. Rischi di fattibilità

1. **Accordi con i gestori** (critico): senza contratti, nessun pagamento reale.
2. **Copertura dati zone**: costo elevato di digitalizzazione e manutenzione.
3. **Precisione GPS in centro storico**: canyon urbani → necessità di conferma utente.
4. **Revisione degli store**: localizzazione in background deve essere giustificata e documentata.
5. **Regolamentazione pagamenti** (PSD2): il modello di incasso (agente commerciale, marketplace,
   incasso per conto del gestore) richiede consulenza legale.
