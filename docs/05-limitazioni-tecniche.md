# 05 — Registro delle limitazioni tecniche

Regola 10 del progetto: ogni limitazione nota è documentata qui e, quando rilevante per
l'utente, comunicata nell'app.

| ID | Limitazione | Conseguenza | Come la gestiamo |
|---|---|---|---|
| L1 | Activity Recognition (iOS/Android) non distingue auto, moto, bus, taxi. | Possibile rilevamento di "guida" su mezzi non propri. | Avvio automatico solo con veicolo confermato (BT/CarPlay/Android Auto associato); altrimenti richiesta di conferma. |
| L2 | iOS non notifica alle app la connessione Bluetooth generica dell'auto in background. | Segnale BT meno disponibile su iOS. | CarPlay (route audio) quando l'app è attiva; automazione Comandi opzionale; fallback su pattern di attività + posizione. |
| L3 | iOS: massimo 20 regioni monitorate; Android: 100 geofence. | Non si possono monitorare tutte le zone di una città. | Matching zone on-device su pacchetto locale; geofence usati solo per il veicolo parcheggiato e per risvegli. |
| L4 | L'OS può ritardare gli eventi (Doze, App Standby, Low Power Mode, OEM). | Avvio/rientro rilevati in ritardo. | Ora di inizio sosta = istante di discesa stimato, non di elaborazione; se il ritardo supera la soglia → notifica e conferma utente. Diagnostica in dashboard. |
| L5 | Accuratezza GPS urbana tipica 5–30 m, peggiore in canyon urbani e parcheggi coperti. | Ambiguità al confine tra zone o tra zona blu e strada libera. | Matching consapevole dell'accuratezza: il cerchio di incertezza deve essere interamente dentro la zona, altrimenti conferma utente. |
| L6 | Non esiste un dataset nazionale delle strisce blu. | Copertura limitata alle città mappate. | Copertura dichiarata in app; nessun automatismo fuori copertura. |
| L7 | Le API dei gestori italiani non sono pubbliche. | Nessun pagamento reale senza contratto. | Gateway simulato nell'MVP, **etichettato come simulazione nell'interfaccia**. |
| L8 | Le zone blu possono avere stalli riservati (residenti, carico/scarico, disabili) nella stessa via. | L'app non sa se lo stallo specifico è a pagamento. | Testo informativo; l'utente resta responsabile del rispetto della segnaletica. |
| L9 | Accelerometro/giroscopio non campionabili continuamente in background su iOS. | Nessuna classificazione custom continua. | Si usano le attività classificate dal coprocessore di movimento (con query sullo storico al risveglio). |
| L10 | Permesso "Sempre" può essere revocato o declassato dall'utente/OS. | Monitoraggio interrotto. | Controllo all'avvio e periodico; notifica immediata e dashboard rossa. |
| L11 | Commissioni fisse PSP su importi piccoli. | Costo elevato per sosta. | Vedi `04`, criticità 2. |
| L12 | Più telefoni dello stesso nucleo nello stesso veicolo. | Doppio rilevamento. | Una sessione aperta per veicolo (vincolo server); il veicolo è associato al proprietario. |
| L13 | Backend: il riconciliatore e i limiti di frequenza girano in memoria in ogni istanza. | Con più istanze, il riconciliatore lavora in parallelo e i limiti sono per istanza. | Le operazioni sono idempotenti (chiavi verso gestore e PSP), quindi un doppio passaggio non addebita due volte; prima del rilascio multi-istanza: lock consultivo PostgreSQL per il riconciliatore e limiti a livello di gateway. |
| L14 | Backend: notifiche push solo registrate nel log (nessun invio APNs/FCM). | L'utente non riceve la notifica dello stop di sicurezza lato server. | Modulo M8; finché manca, l'app mostra comunque lo stato al prossimo controllo (`/status`). |
| L15 | L'app si collega al backend solo con un'identità di sviluppo (`DEV_AUTH`), non con Apple/Google. | Il collegamento al server è possibile solo verso un server di test. | Accesso OIDC nell'app insieme al primo ambiente di produzione; il server verifica già i token OIDC. |
| L16 | Revocare il metodo di pagamento sul telefono non lo rimuove dal server. | Il server conserva il riferimento (simulato) dell'ultimo metodo. | Il telefono non avvia soste senza mandato; endpoint di revoca da aggiungere con il PSP reale (Fase 3). |
| L17 | Le strisce blu su OpenStreetMap sono poche e incomplete (es. Roma centro: 3 strade e ~18 parcheggi a raso nel dicembre 2026). | Molti parcheggi a pagamento reali non vengono riconosciuti. | Il parcheggio fuori zona è sempre notificato, mai ignorato in silenzio; avvio manuale e "Simula una sosta qui"; in produzione servono i dati dei Comuni/gestori. |
| L18 | Tariffe e orari OSM spesso mancano: si usano valori indicativi per città o una stima. | Importo e fasce orarie mostrati possono differire dal cartello. | Ogni zona mostra l'origine ("indicativa", "stimata"); le zone OSM non sono mai "verificate", quindi l'app chiede sempre conferma; nessun pagamento reale nella demo. |
| L19 | Il download OSM rivela al servizio Overpass l'area approssimativa (riquadro di ~13 km) e l'indirizzo IP. | Informazione di posizione grossolana verso un terzo. | Funzione disattivata di default, consenso esplicito, riquadro a griglia fissa (mai la posizione esatta), dati conservati solo sul telefono. |
| L20 | La mappa scarica i tile da OpenFreeMap (mappa 3D) o CARTO (mappa semplice). | I fornitori vedono le aree visualizzate e l'IP; serve rete. OpenFreeMap è un servizio gratuito senza garanzie di disponibilità. | Cache locale; in produzione, tile da un fornitore con contratto o self-hosted. |
| L21 | La mappa 3D (OpenGL) non è verificabile nei test automatici e può essere lenta su telefoni datati. | Possibili problemi grafici non visti in sviluppo. | Interruttore *Mappa 3D* in Impostazioni per tornare alla mappa semplice. |
