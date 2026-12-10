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

**Non ancora presenti:** registrazione/autenticazione (dipende dal backend M7) e pagamento reale (Fase 3).

## Limitazioni specifiche Android

| ID | Limitazione | Gestione |
|---|---|---|
| A1 | Se il processo muore durante la guida, lo stato del rilevatore (in memoria) si perde. | La transizione di attività o il Bluetooth successivi lo ricostruiscono. Se il parcheggio avviene in quel momento senza nuovi segnali, la sosta non viene rilevata: la dashboard lo mostra e resta il pulsante manuale. |
| A2 | Android 12+ vieta di avviare servizi in primo piano dal background, salvo eccezioni. | Avvio solo da eventi esenti (transizioni di attività, geofence, boot) o con l'app aperta; gli errori vengono mostrati nella diagnostica. |
| A3 | Alcuni produttori terminano le app in background in modo aggressivo. | Avviso in dashboard per l'ottimizzazione della batteria; guide per produttore in Fase 4. |
| A4 | Android Auto non identifica quale auto: si usa il veicolo predefinito. | Con più veicoli si consiglia di associare il Bluetooth. |
| A5 | Le versioni delle librerie AndroidX sono fissate a quelle compatibili con Kotlin 2.0.21 / AGP 8.7. | Aggiornamento coordinato del toolchain in Fase 5. |

## Prova manuale (modalità simulazione)

1. Installa l'APK debug (`./gradlew :androidApp:installDebug`).
2. Completa l'onboarding, aggiungi un veicolo e associa il Bluetooth dell'auto.
3. In **Pagamenti** attiva il metodo simulato; in **Impostazioni** crea una zona DEMO.
4. Guida, parcheggia, spegni l'auto e allontanati a piedi: arriva la notifica di conferma zona
   (la zona DEMO non è verificata, quindi l'app chiede sempre conferma).
5. Conferma: notifica "SOSTA ATTIVA · SIMULAZIONE". Torna all'auto: "La tua sosta è terminata?".
