# 06 — App Android (modulo M5)

Stato: **compila e supera lint; non ancora provata su un dispositivo reale.** In questo ambiente
non è disponibile un emulatore (manca la virtualizzazione hardware). I test su strada sono il
primo passo della Fase 4.

## Come funziona in background

| Meccanismo | Quando | Perché |
|---|---|---|
| Activity Recognition Transition API | Sempre, se il monitoraggio è attivo | Bassissimo consumo; risveglia l'app quando si sale in auto. È anche un'eccezione di Android 12+ che consente di avviare il servizio in primo piano dal background. |
| Servizio in primo piano `location` | Solo durante viaggio, sosta candidata o sosta aperta | Notifica persistente: l'utente vede sempre quando l'app usa la posizione. GPS ad alta precisione ogni 3 s in viaggio, precisione bilanciata ogni 30 s durante la sosta. |
| Broadcast Bluetooth ACL | Sempre (receiver nel manifest) | Connessione/disconnessione dell'autoradio registrata = segnale forte "sono nella mia auto" / "motore spento". |
| Android Auto (`CarConnection`) | Mentre il servizio è attivo | Proiezione attiva = viaggio sul veicolo predefinito. |
| Geofence di 100 m attorno all'auto | Dalla sosta al rientro | Risveglia l'app quando l'utente si avvicina, anche se il processo è stato terminato. |
| WorkManager ogni 15 min | Con monitoraggio attivo o sosta aperta | Rete di sicurezza: recupero, comandi in coda, rinnovi, promemoria, tetti. |
| `BOOT_COMPLETED` | Dopo il riavvio del telefono | Recupero delle soste e ripristino del geofence. |

## Sicurezza dei dati sul dispositivo

- Database SQLCipher (AES-256); passphrase casuale cifrata con una chiave AES-GCM non esportabile
  dell'Android Keystore.
- `allowBackup=false` e regole di estrazione che escludono tutti i dati da backup e trasferimenti.
- Nessuna traccia di percorso salvata: le posizioni di viaggio vivono solo nel rilevatore in memoria.

## Schermate implementate

Onboarding con consenso separato (GDPR) e richiesta della posizione in background in un secondo
passaggio · Dashboard con diagnostica "semaforo" e azioni correttive · Monitoraggio (interruttore
pausa, fase corrente) · Dettaglio sosta (tutti gli stati, cronologia per contestazioni) · Conferma
zona · Riepilogo "La tua sosta è terminata?" con CONFERMA E TERMINA / PROLUNGA (anche come azioni
della notifica) · Storico soste e pagamenti · Veicoli (targa, tipo, Bluetooth) · Pagamenti
(solo simulato) · Impostazioni (privacy, limiti di sicurezza, notifiche, cancellazione dati,
zona DEMO in simulazione).

**Collegamento (M7b):** in Impostazioni → Collegamento si sceglie tra *Simulazione sul telefono*
(predefinita: gestore e pagamenti simulati sul dispositivo, nessun server, nessun dato inviato) e
*Server di sviluppo* (le soste passano dal backend di `docs/07`). Regole:
- la modalità si cambia solo senza soste aperte: una sosta si chiude dove è stata avviata;
- se il collegamento fallisce si torna alla simulazione sul telefono e l'errore viene mostrato;
- i token del server sono cifrati con una chiave dell'Android Keystore;
- le zone del server sono accettate solo con firma Ed25519 valida; la chiave è fissata al primo
  collegamento (*trust on first use*) e un cambio di chiave blocca l'aggiornamento;
- l'identità verso il server di sviluppo è un identificativo casuale dell'installazione
  (server con `DEV_AUTH=true`): l'accesso con Apple/Google arriverà con il primo server di produzione;
- solo la build debug consente HTTP in chiaro (server sulla rete locale).

Il gestore simulato sul telefono salva il proprio stato a ogni operazione: se Android chiude l'app
durante una sosta, alla riapertura la sosta è ancora chiudibile (come presso un gestore vero).

**Non ancora presenti:** accesso con Apple/Google e pagamento reale (Fase 3).

## Alpha 0.3.0: interfaccia a mappa e parcheggi reali

**Schermata principale stile navigatore.** Mappa a tutto schermo (osmdroid, tile CARTO Voyager e
Dark Matter su dati OpenStreetMap) con le zone a pagamento conosciute, la posizione e un segnaposto
giallo "P" dove l'app ha rilevato l'auto parcheggiata. In basso un pannello con un solo stato e
un'azione principale per volta:

| Stato | Cosa mostra |
|---|---|
| Pronto | "Dove parcheggi oggi?", Avvia sosta qui, quante zone note ci sono entro 1 km |
| In viaggio / fermo nel traffico | conferma che il rilevamento funziona; nessuna sosta parte ai semafori |
| Auto parcheggiata | dove e quando, esito (es. "Nessuna zona a pagamento nota qui"), Simula una sosta qui / Non devo pagare |
| Da confermare | zona proposta, Conferma la zona |
| Sosta attiva | cronometro grande, importo e tariffa, Termina / Dettagli |
| Sei tornato? | come sopra, con l'invito a chiudere |

In alto restano sempre visibili lo stato dell'app (tocca per la diagnostica con "Risolvi") e il
contrassegno **DEMO**. Font Nunito (licenza OFL, in `assets/licenses`), tema chiaro e scuro.
Le schermate si rigenerano senza telefono con
`./gradlew :androidApp:testDebugUnitTest --tests '*HomeScreenshotTest*'` (Robolectric + Roborazzi,
immagini in `androidApp/build/outputs/roborazzi/`; la mappa vi è sostituita da un disegno).

**Mappa 3D (0.3.1).** Con l'impostazione *Mappa 3D* (attiva di default) la mappa usa MapLibre con
tile vettoriali **OpenFreeMap** (gratuite, senza chiave, dati OpenStreetMap): vista inclinata di
55°, edifici in rilievo (stile chiaro "liberty"; lo stile scuro ha edifici piatti), zone a
pagamento come piastre blu rialzate e l'auto parcheggiata come gettone giallo 3D. All'apertura la
mappa si centra subito sull'ultima posizione nota e poi su quella precisa (prima restava su Roma
o sull'auto: la posizione arrivava dopo la creazione della mappa e non veniva più applicata).
Pulsanti sulla mappa: **2D/3D** e **la mia posizione**; la posizione mostra anche la direzione.
Spegnendo *Mappa 3D* si torna alla mappa semplice osmdroid. Gli APK sono divisi per processore
(`arm64-v8a` per quasi tutti i telefoni recenti) più uno universale.

**La tua auto in 3D (0.3.2).** In *Veicoli → Personalizza* (o quando aggiungi un veicolo) scegli
carrozzeria (utilitaria, berlina, coupé, sportiva, SUV, station wagon; per le moto una moto) e
colore. L'auto è un vero modello 3D disegnato dall'app (`ui/car/Car3D.kt`: profilo laterale
smussato ed estruso, abitacolo più stretto, vetri, ruote cilindriche, fari, ombra), senza file da
scaricare. Sulla mappa l'auto parcheggiata poggia su uno stallo dipinto a terra con la "P" e ha
accanto il cartello del parcheggio; all'apertura, dopo aver inquadrato la tua posizione, la mappa
vola sull'auto (zoom ravvicinato, vista inclinata) e l'auto "atterra" con un piccolo rimbalzo.
Il pulsante con l'auto sulla mappa ripete il volo. Tavola di tutte le carrozzerie:
`./gradlew :androidApp:testDebugUnitTest --tests '*Car3DRenderTest*'`.

**Mappa 3D con i parcheggi e la tua auto come posizione (0.3.3).** Mentre guidi la tua posizione
è la tua auto 3D, girata nella direzione di marcia (ridisegnata a passi di 15° anche quando ruoti o
inclini la mappa); quando l'auto è parcheggiata e sei a piedi torni il puntino blu. I palazzi sono
in rilievo (stile "liberty"; nel tema scuro li aggiunge l'app dai dati OpenMapTiles). I parcheggi
si vedono per come sono: lungo la strada le strisce blu con gli stalli tratteggiati, i parcheggi a
raso come piastre blu, e sopra un'etichetta con la tariffa ("≈1,20 €/h" se indicativa,
"Gratis ora" fuori orario). Anteprima su dati reali: `tools/map-preview`.

**Sosta su strada com'è davvero (0.3.4).** Le strisce blu non sono più un corridoio largo
attorno alla via: l'app ricostruisce dai tag OpenStreetMap **su quale lato** della strada si paga
(`parking:left|right|both`), **come sono disposti gli stalli** (in linea, a spina di pesce a 45°,
a pettine; `parking:{lato}:orientation` o lo schema vecchio `parking:lane:{lato}`) e a che distanza
dall'asse sta il marciapiede (`width`, altrimenti corsie × 3,2 m o la classe della strada). Sulla
mappa si vedono la corsia di sosta lungo il marciapiede e le **linee blu dei singoli stalli**
(5 × 2 m in linea, larghi 2,5 m a spina e a pettine), lasciando liberi gli incroci; l'etichetta
della tariffa sta sulla corsia. Esempio reale: Lungotevere degli Altoviti, sosta solo sul lato del
fiume, in linea; sul lato opposto divieto di fermata, e lì l'app non disegna nulla. Il codice è
in `shared/.../zone/StreetLayout.kt` (`StallGeometry`).
Il **rilevamento** usa ancora il corridoio di 12 m per lato (tolleranza dell'errore GPS): la
segnaletica è solo per la mappa. I parcheggi OSM già scaricati vengono riscaricati una volta
per avere la nuova geometria.

**Perché nella 0.2.0 la sosta non partiva.** Il parcheggio veniva rilevato, ma fuori da ogni zona
conosciuta (o senza metodo di pagamento) la politica di avvio scartava la sosta **senza dirlo**.
Ora ogni parcheggio rilevato viene registrato (segnaposto sulla mappa), l'esito è sempre
notificato ("Hai parcheggiato… nessuna zona a pagamento nota qui") e in simulazione si può provare
la sosta in quel punto con **Simula una sosta qui**. In Impostazioni → *Diario del rilevamento*
c'è la cronologia di cosa l'app ha capito (guida, sosta, discesa, rientro), solo sul telefono.

**Parcheggi reali da OpenStreetMap** (Impostazioni → *Parcheggi reali*, disattivato di default;
la schermata principale lo propone). L'app interroga Overpass per il riquadro attorno a sé e
importa:
- strade con sosta a pagamento (`parking:*:fee`/`condition=ticket`, anche lo schema vecchio
  `parking:condition:*`): per il rilevamento un corridoio di 12 m per lato, sulla mappa la corsia
  e gli stalli sul lato reale (vedi 0.3.4);
- parcheggi a raso `amenity=parking` con `fee=yes`; esclusi interrati, multipiano, privati e
  riservati ai clienti.

La tariffa è quella mappata (`charge`) se c'è; altrimenti una **tariffa indicativa per città**
(Roma 1,20 €/h, Milano 2,00, Torino 1,70, Bologna 1,80; fonte: sicurauto.it, 2026) oppure
1,50 €/h "stimata". Gli orari sono quelli mappati (`fee:conditional`) o, in mancanza,
lun–sab 8–20. Ogni zona mostra la nota sull'origine dei dati. **Sono dati dimostrativi:** non
sostituiscono il cartello e i costi non sono reali (nessun pagamento parte).
Google Maps non è utilizzabile (i termini vietano di salvarne i dati) e le app dei gestori non
espongono dati riutilizzabili.

## Limitazioni specifiche Android

| ID | Limitazione | Gestione |
|---|---|---|
| A1 | Se il processo muore durante la guida, lo stato del rilevatore (in memoria) si perde. | La transizione di attività o il Bluetooth successivi lo ricostruiscono. Se il parcheggio avviene in quel momento senza nuovi segnali, la sosta non viene rilevata: la dashboard lo mostra e resta il pulsante manuale. |
| A2 | Android 12+ vieta di avviare servizi in primo piano dal background, salvo eccezioni. | Avvio solo da eventi esenti (transizioni di attività, geofence, boot) o con l'app aperta; gli errori vengono mostrati nella diagnostica. |
| A3 | Alcuni produttori terminano le app in background in modo aggressivo. | Avviso in dashboard per l'ottimizzazione della batteria; guide per produttore in Fase 4. |
| A4 | Android Auto non identifica quale auto: si usa il veicolo predefinito. | Con più veicoli si consiglia di associare il Bluetooth. |
| A5 | Le versioni delle librerie AndroidX sono fissate a quelle compatibili con Kotlin 2.0.21 / AGP 8.7. | Aggiornamento coordinato del toolchain in Fase 5. |

## Prova manuale (modalità simulazione)

1. Installa l'APK debug (`./gradlew :androidApp:installDebug`, oppure copia `androidApp-debug.apk`
   sul telefono e consenti l'installazione da origini sconosciute). Lascia **Impostazioni →
   Collegamento** su *Simulazione sul telefono*.
2. Completa l'onboarding, aggiungi un veicolo e associa il Bluetooth dell'auto.
3. In **Pagamenti** attiva il metodo simulato; consenti il download dei **parcheggi reali**
   (o, dove OpenStreetMap non ne ha, crea una zona DEMO).
4. Guida, parcheggia, spegni l'auto e allontanati a piedi: arriva la notifica di conferma zona
   (la zona DEMO non è verificata, quindi l'app chiede sempre conferma).
5. Conferma: notifica "SOSTA ATTIVA · SIMULAZIONE". Torna all'auto: "La tua sosta è terminata?".

### Prova senza guidare

Con l'app aperta: **Avvia sosta qui** dalla schermata principale (in simulazione, se non ci sono zone
note attorno a te, viene creata una zona dimostrativa),
scegli la zona, attendi la conferma, poi chiudi la sosta dal dettaglio. Utile per verificare
schermate, notifiche, importi e storico prima della prova in auto.

### Prova con il server di sviluppo (facoltativa)

Sul computer, nella stessa rete Wi-Fi del telefono: PostgreSQL + PostGIS, poi
`DEV_AUTH=true SIMULATION=true ./gradlew :backend:run` con le variabili di `backend/.env.example`;
importa un pacchetto zone (`POST /v1/admin/zones/packs`). Nell'app: Impostazioni → Collegamento →
indirizzo `http://<IP-del-computer>:8080` → **Collega**. Le zone DEMO del telefono non esistono sul
server: in questa modalità si usano solo le zone scaricate.
