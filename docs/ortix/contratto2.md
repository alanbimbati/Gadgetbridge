# Stato di Syncthing da Ortix (contratto 2) — versione 2026.11.1-ortix.3

## Intento

Ogni app Ortix con dati in una cartella deve leggere lo stato di condivisione da Ortix (`it.ortix.file`) e
mostrarlo con gli stessi testi. Ortix Smartwatch finora lo chiedeva direttamente a Syncthing-Fork, con una chiave
API copiata a mano. Ora lo chiede a Ortix con il client comune `it/ortix/centro/CentroOrtix.kt`, copiato senza
modifiche. L'app chiede, Ortix risponde: l'app non avvia Syncthing, non tiene chiavi di Ortix e non condivide nulla.

## Che cosa cambia per chi usa l'app

- Nella schermata Sincronizzazione c'è il riquadro «Sincronizzazione» con lo stato letto da Ortix: titolo breve,
  spiegazione scritta da Ortix, dispositivi, conflitti e l'avviso che non è una copia di sicurezza.
- «Usa la cartella di Ortix» apre la conferma in Ortix. Dopo il sì l'app scrive nella cartella assegnata
  (di solito `Ortix/Smartwatch`) attraverso l'accesso dato da Ortix. I file della cartella di prima restano dove
  sono: l'app non li sposta e non li cancella. I dati stanno nel database dell'app e vengono riscritti nella nuova.
- «Condividi», «Smetti di condividere» e «Apri Ortix» aprono le schermate di Ortix.
- Se in Ortix la cartella viene tolta all'app, la sincronizzazione si ferma con un messaggio; se cambia, l'app
  rilegge tutto dalla cartella nuova.
- La scheda in Oggi mostra lo stesso titolo breve.

## Che cosa non cambia

- La sincronizzazione resta spenta finché non la si accende.
- Senza Ortix l'app va come prima: cartella scelta con il selettore di Android e, per chi l'ha già impostata, la
  lettura diretta da Syncthing-Fork con la chiave. Con Ortix che risponde quel riquadro si vede solo se la chiave
  c'è già.
- Formato dei file, unione, copia completa cifrata, permessi.

## Criteri di accettazione

1. `CentroOrtix.kt` identico all'originale (SHA-256 `b86c24dc…3c2f`); nel manifest solo `<queries>` per
   `it.ortix.file`, nessun permesso nuovo.
2. Nessuna lettura dal client sul thread principale. Niente chiavi o identificativi nel registro.
3. Testi e titoli come nella guida, coperti da test:
   Ortix assente, Ortix che non risponde, ogni codice, «non collegata» con spiegazione uguale al titolo,
   dispositivi, conflitti.
4. Senza Ortix: nessun arresto, testo «serve l'app Ortix», tutto il resto come nella ortix.2.
5. Aggiornamento dalla ortix.2 con dati, cartella e scelte conservati.
6. Con Ortix firmato: conferma, ritorno senza riavviare, scrittura nella cartella assegnata, annullamento
   senza effetti. Dove non si è potuto provare, è scritto nelle note delle prove.

## Scelte da conoscere

- La cartella di Ortix si riconosce dall'autorità dell'Uri salvato (`it.ortix.file.cartelle`): non serve
  un'impostazione in più.
- Se Ortix non risponde (succede su Android 7 quando non è in esecuzione) l'app continua a scrivere con
  l'accesso già salvato e non mostra la spiegazione generica di Ortix.
- L'avviso «quello che elimini qui sparisce anche di là» è quello comune e vale per i file della cartella.
  Le misure cancellate dentro l'app, invece, non si cancellano sugli altri telefoni: resta com'era.

## Prove fatte (30 dicembre 2026)

- Test `it.ortix.*`: 49 passati. Lint `NewApi`: 0. Permessi identici alla ortix.2 (77), stessa firma.
- Emulatore Android 15 senza Ortix, dati finti: aggiornamento dalla ortix.2, prima sincronizzazione, testo
  «serve l'app Ortix», copia cifrata: 23 controlli su 23 (`tools/ortix/prove/prova.py a1`, passo `senza_ortix`).
- Telefono di prova con Android 7 e Ortix 0.9.0: Ortix mai aperto, apertura e ritorno, annullamento, conferma,
  adozione della cartella, scrittura e rilettura della copia cifrata, «Condividi». Nessun arresto.
- Lì è emerso un difetto più vecchio: `Stato(...).use` faceva cadere l'app su Android 7-9. Corretto con `Closeable`.
- Non provato: secondo dispositivo collegato, «Smetti di condividere», rotazione, riavvio, orologio vero.
