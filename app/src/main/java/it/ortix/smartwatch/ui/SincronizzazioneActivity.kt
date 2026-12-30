/*  Copyright (C) 2026 Alan Bimbati

    This file is part of Ortix Smartwatch, a modified version of Gadgetbridge.

    Ortix Smartwatch is free software: you can redistribute it and/or modify
    it under the terms of the GNU Affero General Public License as published
    by the Free Software Foundation, either version 3 of the License, or
    (at your option) any later version. It comes WITHOUT ANY WARRANTY.
    See <https://www.gnu.org/licenses/>. */
package it.ortix.smartwatch.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.text.format.DateUtils
import android.text.format.Formatter
import android.view.MenuItem
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.setPadding
import androidx.core.view.updatePadding
import androidx.core.widget.NestedScrollView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import it.ortix.centro.CentroOrtix
import it.ortix.centro.CentroOrtix.Codici
import it.ortix.smartwatch.sync.CasoOrtix
import it.ortix.smartwatch.sync.CopiaTrovata
import it.ortix.smartwatch.sync.Ortix
import it.ortix.smartwatch.sync.Segnali
import it.ortix.smartwatch.sync.Segreti
import it.ortix.smartwatch.sync.Sincro
import it.ortix.smartwatch.sync.StClient
import it.ortix.smartwatch.sync.StStato
import it.ortix.smartwatch.sync.StVista
import it.ortix.smartwatch.sync.Syncthing
import it.ortix.smartwatch.sync.TestiOrtix
import it.ortix.smartwatch.sync.VistaOrtix
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nodomain.freeyourgadget.gadgetbridge.R
import nodomain.freeyourgadget.gadgetbridge.activities.AbstractGBActivity
import nodomain.freeyourgadget.gadgetbridge.activities.BackupRestoreProgressActivity

/** Cartella, copie complete e stato di Syncthing. Dice solo ciò che è stato controllato. */
class SincronizzazioneActivity : AbstractGBActivity() {
    private lateinit var s: Sincro
    private lateinit var m: Mattoni
    private lateinit var pagina: LinearLayout
    private var vista: StVista? = null
    private var segnali = Segnali()
    private var percorso: String? = null
    private var occupata: String? = null
    private lateinit var centro: CentroOrtix
    /** Lo stato letto da Ortix; null finché non è arrivata la prima risposta. */
    private var ortix: VistaOrtix? = null
    /** È stata aperta la conferma di Ortix: al ritorno, se la cartella c'è, la si usa. */
    private var attesaOrtix = false

    private val scegli = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) { s.scegli(uri); vista = null; lavora("Prima sincronizzazione in corso…") { s.esegui(); null } }
    }
    private var esportata: ((String) -> Unit)? = null
    private val apriEsportazione = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) lifecycleScope.launch {
            val k = withContext(Dispatchers.IO) { runCatching { contentResolver.openInputStream(uri)?.use(Syncthing::keyFromExport) }.getOrNull() }
            if (k == null) dillo("Nessuna chiave leggibile in questo file. Se l'esportazione ha una password, copia la chiave da Syncthing.") else esportata?.invoke(k)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        s = Sincro(this); m = Mattoni(this); centro = CentroOrtix(this)
        attesaOrtix = savedInstanceState?.getBoolean(ATTESA) ?: false
        pagina = m.colonna(16)
        val scorri = NestedScrollView(this).apply { addView(pagina); clipToPadding = false }
        ViewCompat.setOnApplyWindowInsetsListener(scorri) { v, i -> v.updatePadding(bottom = i.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime()).bottom); i }
        setContentView(scorri)
        disegna()
        // Al ritorno da Syncthing si riguarda subito; con la chiave lo stato si segue finché la schermata è aperta.
        // La chiave può arrivare a schermata già aperta: il giro continua sempre, e ricontrolla solo se c'è.
        // Lo stato di Ortix si rilegge al ritorno e a ogni suo avviso, finché la schermata è in primo piano.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                val osservatore = centro.osserva { lifecycleScope.launch { ricontrolla() } }
                try { ricontrolla(ritorno = true); while (isActive) { delay(10_000); if (s.segreti.ha(Segreti.SYNCTHING)) ricontrolla() } }
                finally { centro.smetti(osservatore) }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) { super.onSaveInstanceState(outState); outState.putBoolean(ATTESA, attesaOrtix) }

    override fun onOptionsItemSelected(item: MenuItem): Boolean { if (item.itemId == android.R.id.home) { finish(); return true }; return super.onOptionsItemSelected(item) }

    /** [ritorno]: la schermata è appena tornata in primo piano, magari dalla conferma di Ortix. */
    private suspend fun ricontrolla(ritorno: Boolean = false) {
        val o = withContext(Dispatchers.IO) { Ortix.leggi(applicationContext) }
        ortix = o
        if (ritorno && attesaOrtix) {
            // Conferma data: si usa la cartella. Annullata: non cambia niente.
            attesaOrtix = false
            if (o.assegnata) { usa(o); return }
        }
        if (s.cartella != null && occupata == null) withContext(Dispatchers.IO) { runCatching { percorso = s.collegamento().percorso; if (!s.conOrtix) { segnali = s.segnali(); vista = s.vista() } } }
        disegna()
    }

    /** Passa alla cartella assegnata da Ortix e ci scrive subito. I file della cartella di prima non si toccano. */
    private fun usa(o: VistaOrtix) {
        if (occupata != null) return
        if (s.conOrtix && s.accesa) { disegna(); return }
        if (!s.usaOrtix(o)) { dillo(TestiOrtix.NON_APERTO); disegna(); return }
        vista = null; percorso = o.percorso
        lavora("Prima sincronizzazione in corso…") { s.esegui(); null }
    }

    private fun apriOrtix() {
        val i = packageManager.getLaunchIntentForPackage(CentroOrtix.PACCHETTO)
        if (i == null || runCatching { startActivity(i) }.isFailure) dillo(TestiOrtix.NON_APERTO)
    }

    /** Le richieste aprono una schermata di Ortix: decide la persona, lì. */
    private fun chiediAOrtix(richiesta: () -> Boolean) { if (!richiesta()) dillo(TestiOrtix.NON_APERTO) }

    private fun usaCartellaDiOrtix() {
        val o = ortix ?: return
        // Già assegnata in Ortix: non c'è niente da confermare di nuovo.
        if (o.assegnata) { usa(o); return }
        if (centro.richiediCartella(this, percorso.takeIf { s.cartella != null && !s.conOrtix })) attesaOrtix = true else dillo(TestiOrtix.NON_APERTO)
    }

    /** Lo stato secondo Ortix, con i testi comuni a tutte le app Ortix. */
    private fun Mattoni.riquadroOrtix() = pagina.scheda {
        val o = ortix
        titolo(TestiOrtix.SEZIONE)
        when {
            o == null -> nota("Controllo in corso…")
            !o.pronto -> { nota(o.titolo); if (o.caso == CasoOrtix.NON_RISPONDE) addView(bottone(TestiOrtix.APRI) { apriOrtix() }) }
            else -> {
                val nostra = s.conOrtix && s.accesa
                addView(riga().apply {
                    setPadding(0, dp(8), 0, 0)
                    val (d, t) = aspettoOrtix(o, this@riquadroOrtix)
                    addView(icona(d, t)); addView(testo(o.titolo, 16f, if (o.codice == Codici.AGGIORNATA || o.codice == Codici.ERRORE || o.codice == Codici.SPENTO) t else forte, true))
                })
                o.spiegazione?.let { nota(it) }
                if (o.assegnata) {
                    o.dispositivi.forEach { nota(it) }
                    if (o.numeroConflitti > 0) { nota(TestiOrtix.conflitti(o.numeroConflitti), errore); o.conflitti.forEach { nota(it, sopra = 2) } }
                    nota(TestiOrtix.NON_COPIA)
                }
                if (!nostra) {
                    if (o.assegnata) nota("Ortix Smartwatch non sta ancora usando questa cartella" + (o.percorso?.let { " ($it)" } ?: "") + ".")
                    addView(bottone(TestiOrtix.USA, s.cartella == null || !s.accesa) { usaCartellaDiOrtix() }.apply { isEnabled = occupata == null })
                } else {
                    addView(bottone(TestiOrtix.CONDIVIDI) { chiediAOrtix { centro.richiediCondivisione(this@SincronizzazioneActivity) } })
                    if (o.condivisa) addView(bottone(TestiOrtix.REVOCA) { chiediAOrtix { centro.richiediRevoca(this@SincronizzazioneActivity) } })
                }
                addView(bottone(TestiOrtix.APRI) { apriOrtix() })
            }
        }
    }

    private fun lavora(che: String, fai: () -> String?) {
        if (occupata != null) return
        occupata = che; disegna()
        lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) { runCatching(fai) }
            occupata = null
            r.onSuccess { it?.let(::dillo) }.onFailure { dillo(it.message ?: "Non è riuscita.") }
            ricontrolla(); disegna()
        }
    }

    private fun dillo(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()
    private fun quando(t: Long) = if (System.currentTimeMillis() - t < 60_000) "adesso" else DateUtils.getRelativeTimeSpanString(t, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()

    private fun disegna() = with(m) {
        pagina.removeAllViews()
        occupata?.let { pagina.scheda { titolo(it); nota("Puoi uscire da questa schermata: se si interrompe, riprende da sola.") } }
        if (s.cartella == null || !s.accesa) spenta() else accesa()
    }

    private fun Mattoni.spenta() {
        pagina.scheda {
            titolo("I tuoi dati su più dispositivi, senza server")
            nota("Scegli una cartella e l'app ci scrive passi, battito, ossigeno, sonno, allenamenti e le altre misure dell'orologio. Syncthing la porta sugli altri tuoi dispositivi. Un altro telefono con Ortix Smartwatch li rilegge e li unisce ai suoi, senza doppioni e senza cancellare nulla.")
        }
        pagina.scheda {
            titolo("Sono dati di salute")
            nota("I file sono in chiaro: li legge chiunque possa aprire quella cartella, su questo telefono e su ogni dispositivo collegato. Gli allenamenti con il GPS contengono i luoghi in cui sei stato.")
            nota("Chiavi dell'orologio, password, contatti e notifiche non ci sono. Per salvare anche quelli c'è la copia completa, cifrata con una password tua.")
            nota("È spenta finché non scegli una cartella. Puoi spegnerla quando vuoi: i file già scritti restano dove sono.")
            // Con Ortix pronto la strada principale è la sua cartella, nel riquadro qui sotto.
            addView(bottone(if (s.cartella == null) "Ho capito, scegli la cartella" else "Ho capito, riaccendi", s.cartella != null || ortix?.pronto != true) {
                val c = s.cartella
                if (c == null) scegli.launch(null) else { s.scegli(c); lavora("Sincronizzazione in corso…") { s.esegui(); null } }
            })
            if (s.cartella != null) addView(bottone("Scegli un'altra cartella") { scegli.launch(null) })
        }
        riquadroOrtix()
    }

    private fun Mattoni.accesa() {
        pagina.scheda {
            titolo("I tuoi dati")
            val e = s.errore
            when {
                e != null -> nota(e, errore)
                s.ultima == 0L -> nota("Non ancora scritti.")
                else -> { nota("Cartella aggiornata: ${quando(s.ultima)}"); s.messaggio?.let { nota(it) } }
            }
            nota("Cartella: ${percorso ?: s.cartella?.lastPathSegment}\nQuesto telefono scrive in dati/${s.telefono}.\nSi aggiorna da sola ogni sei ore e poco dopo i dati nuovi dell'orologio.")
            addView(bottone("Sincronizza ora", true) { lavora("Sincronizzazione in corso…") { s.esegui(); null } }.apply { isEnabled = occupata == null })
            addView(bottone("Altro…") { altro() }.apply { isEnabled = occupata == null })
        }
        riquadroOrtix()
        // La lettura diretta da Syncthing resta per chi non ha Ortix o aveva già messo la chiave.
        if (!s.conOrtix && (ortix?.pronto != true || s.segreti.ha(Segreti.SYNCTHING))) syncthing()
        copie()
    }

    private fun altro() {
        val voci = arrayOf("Ricontrolla tutti i giorni", "Rileggi tutto", "Cambia cartella", "Spegni la sincronizzazione")
        MaterialAlertDialogBuilder(this).setItems(voci) { _, i ->
            when (i) {
                0 -> lavora("Controllo di tutti i giorni…") { s.esegui(completo = true); "Tutti i giorni sono stati ricontrollati." }
                1 -> chiedi("Rileggere tutto?", "Rilegge ogni file della cartella. Riporta anche orologi e allenamenti che avevi cancellato su questo telefono, se nella cartella ci sono ancora.", "Rileggi") { lavora("Rilettura di tutti i file…") { s.esegui(tutto = true); null } }
                2 -> scegli.launch(null)
                3 -> chiedi("Spegnere la sincronizzazione?", "L'app non scrive e non legge più nella cartella. I file già scritti restano lì e sugli altri dispositivi: se non li vuoi, eliminali tu.", "Spegni") { s.spegni(); disegna() }
            }
        }.show()
    }

    private fun chiedi(titolo: String, testo: String, si: String, fai: () -> Unit) {
        MaterialAlertDialogBuilder(this).setTitle(titolo).setMessage(testo).setPositiveButton(si) { _, _ -> fai() }.setNegativeButton("Annulla", null).show()
    }

    // ---------- Syncthing ----------

    private fun app(): Intent? = APP.firstNotNullOfOrNull { packageManager.getLaunchIntentForPackage(it) }

    private fun Mattoni.syncthing() = pagina.scheda {
        val v = vista; val haChiave = s.segreti.ha(Segreti.SYNCTHING)
        titolo("Syncthing")
        addView(riga().apply {
            setPadding(0, dp(8), 0, 0)
            val (d, t) = aspetto(v)
            addView(icona(d, t)); addView(testo(v?.titolo ?: "Controllo in corso…", 16f, if (v?.stato == StStato.NESSUNO || v == null) forte else t, true))
        })
        v?.dettagli?.forEach { nota(it, if (v.chiaveDaRifare) errore else tenue) }
        v?.avviso?.let { nota(it) }
        if (v != null) {
            if (v.segnale && !v.confermato) nota((if (segnali.sopra) "Una cartella superiore contiene" else "La cartella contiene") + " il segnale di Syncthing" + (segnali.idCartella?.let { " («$it»)" } ?: "") +
                ". Vuol dire che è stata aggiunta a Syncthing su questo telefono, non che Syncthing sia acceso né che i dati siano arrivati altrove." + if (haChiave) "" else " Per saperlo serve la chiave.")
            if (segnali.versioni) nota("Syncthing conserva qui le versioni precedenti dei file: l'app non le legge e non le tocca.")
            if (v.stato == StStato.SPENTO) nota("Apri Syncthing e controlla che sia in esecuzione: può essersi fermato per le sue condizioni, per esempio la batteria o il Wi-Fi. L'app continua a scrivere nella cartella.")
            if (v.stato == StStato.NESSUNO) nota((if (app() == null) "Syncthing non risulta installato: puoi prendere Syncthing-Fork da F-Droid.\n" else "") +
                "Per collegarla: copia il percorso, aggiungi in Syncthing una cartella con quel percorso e condividila con l'altro dispositivo." +
                if (!v.confermato) " Se hai condiviso una cartella superiore, Android può non lasciarla vedere: in quel caso serve la chiave." else "")
        }
        app()?.let { i -> addView(bottone("Apri Syncthing") { runCatching { startActivity(i) }.onFailure { dillo("Syncthing non si apre.") } }) }
        percorso?.let { p -> addView(bottone("Copia percorso") { getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Percorso", p)); dillo("Percorso copiato: $p") }) }
        addView(bottone("Ricontrolla") { vista = null; disegna(); lifecycleScope.launch { ricontrolla() } })
        if (!haChiave || v?.chiaveDaRifare == true) addView(bottone("Inserisci la chiave") { chiave() })
        if (haChiave) addView(bottone("Dimentica la chiave") { chiedi("Dimenticare la chiave?", "L'app non chiederà più conferme a Syncthing. La cartella e i dati restano come sono.", "Dimentica") { s.segreti.togli(Segreti.SYNCTHING); vista = null; lifecycleScope.launch { ricontrolla() } } })
    }

    private fun Mattoni.aspetto(v: StVista?) = aspettoSyncthing(v, this)

    private fun campo(etichetta: String, tipo: Int, occhio: Boolean = false) = TextInputLayout(this).apply {
        hint = etichetta
        if (occhio) endIconMode = TextInputLayout.END_ICON_PASSWORD_TOGGLE
        // Niente stato salvato: ciò che si scrive qui non deve finire fuori dal telefono.
        addView(TextInputEditText(context).apply { inputType = tipo; isSaveEnabled = false; ViewCompat.setImportantForAutofill(this, View.IMPORTANT_FOR_AUTOFILL_NO) })
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = m.dp(8) }
    }

    private val testoSegreto = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD

    private fun finestra(titolo: String, corpo: LinearLayout, si: String, fai: (androidx.appcompat.app.AlertDialog) -> Unit): androidx.appcompat.app.AlertDialog {
        val d = MaterialAlertDialogBuilder(this).setTitle(titolo).setView(NestedScrollView(this).apply { addView(corpo) }).setPositiveButton(si, null).setNegativeButton("Annulla", null).create()
        d.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        d.show()
        d.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener { fai(d) }
        return d
    }

    private fun chiave() {
        val k = campo("Chiave API", testoSegreto, true); val p = campo("Porta", InputType.TYPE_CLASS_NUMBER).apply { editText!!.setText(StClient.PORT.toString()) }
        val corpo = m.colonna(20).apply {
            addView(m.testo("Ogni Syncthing ha una chiave sua. In Syncthing-Fork, con Syncthing in esecuzione:\nImpostazioni → Opzioni di Syncthing → Chiave API. Un tocco la copia."))
            addView(k); addView(p)
            addView(m.testo("Resta cifrata su questo telefono e serve solo a leggere lo stato da Syncthing, qui sul telefono.", sopra = 8))
            addView(m.bottone("Leggila da un'esportazione") {
                chiedi("Leggere la chiave da un'esportazione?", "Scegli il file esportato da Syncthing-Fork (config.zip, senza password). L'app ne legge solo la chiave API. Il file contiene anche le chiavi private di Syncthing: dopo ti conviene eliminarlo.", "Scegli file") {
                    esportata = { k.editText!!.setText(it) }; apriEsportazione.launch(arrayOf("*/*"))
                }
            })
        }
        finestra("Chiave di Syncthing", corpo, "Collega") { d ->
            k.error = null
            lifecycleScope.launch {
                val testo = k.editText!!.text.toString(); val porta = p.editText!!.text.toString().toIntOrNull()?.takeIf { it in 1..65535 } ?: StClient.PORT
                val e = withContext(Dispatchers.IO) { s.collega(testo, porta) }
                if (e != null) k.error = e else { d.dismiss(); dillo("Chiave accettata e salvata cifrata su questo telefono"); vista = null; ricontrolla() }
            }
        }
    }

    // ---------- copie complete ----------

    private fun Mattoni.copie() = pagina.scheda {
        titolo("Copia completa cifrata")
        nota("Serve a ripartire su un telefono nuovo: contiene tutto, anche impostazioni, chiavi dell'orologio e contatti. Esce dal telefono solo cifrata con la tua password. Se ne fa una a settimana e restano le ultime due.")
        s.erroreCopia?.let { nota("L'ultima copia non è riuscita: $it", errore) }
        if (s.copieAttive) nota(if (s.ultimaCopia == 0L) "Nessuna copia ancora." else "Ultima copia: ${quando(s.ultimaCopia)}, riaperta per prova.")
        if (s.copieAttive) addView(bottone("Fai una copia ora") { lavora("Copia completa in corso…") { s.copia(); "Copia scritta e controllata." } }.apply { isEnabled = occupata == null })
        addView(bottone(if (s.copieAttive) "Cambia password" else "Scegli una password") { password() })
        if (s.copieAttive) addView(bottone("Ferma le copie") { chiedi("Fermare le copie complete?", "Quelle già fatte restano nella cartella e si aprono ancora con la loro password.", "Ferma") { s.togliPassword(); disegna() } })
        addView(bottone("Ripristina da una copia") { ripristina() }.apply { isEnabled = occupata == null })
    }

    private fun password() {
        val a = campo("Password", testoSegreto, true); val b = campo("Ripeti la password", testoSegreto, true)
        val corpo = m.colonna(20).apply {
            addView(m.testo("Almeno 10 caratteri. L'app non la conserva e nessuno può recuperarla: se la dimentichi, le copie non si aprono più. Scrivila in un posto sicuro."))
            addView(a); addView(b)
        }
        finestra("Password delle copie", corpo, "Usa questa") { d ->
            a.error = null; b.error = null
            val p = a.editText!!.text.toString()
            when {
                p.length < 10 -> a.error = "Servono almeno 10 caratteri."
                p != b.editText!!.text.toString() -> b.error = "Le due password sono diverse."
                else -> { d.dismiss(); lavora("Copia completa in corso…") { s.impostaPassword(p); s.copia(); "Copia scritta e controllata." } }
            }
        }
    }

    private fun ripristina() = lifecycleScope.launch {
        val copie = withContext(Dispatchers.IO) { runCatching { s.copie() }.getOrDefault(emptyList()) }
        if (copie.isEmpty()) { dillo("Nella cartella non c'è nessuna copia completa."); return@launch }
        MaterialAlertDialogBuilder(this@SincronizzazioneActivity).setTitle("Quale copia?")
            .setItems(copie.map { "${it.nome.removeSuffix(Sincro.ESTENSIONE)}\n${it.telefono}, ${Formatter.formatShortFileSize(this@SincronizzazioneActivity, it.dimensione)}" }.toTypedArray()) { _, i -> apri(copie[i]) }.show()
    }

    private fun apri(copia: CopiaTrovata) {
        val p = campo("Password", testoSegreto, true)
        val corpo = m.colonna(20).apply {
            addView(m.testo("Il ripristino sostituisce tutti i dati, gli orologi e le impostazioni di questo telefono con quelli della copia. Ciò che è solo qui si perde.\n\nPer aggiungere i dati di un altro telefono non serve: basta la sincronizzazione."))
            addView(p)
        }
        finestra("Ripristinare ${copia.nome.removeSuffix(Sincro.ESTENSIONE)}?", corpo, "Sostituisci tutto") { d ->
            p.error = null; d.getButton(android.content.DialogInterface.BUTTON_POSITIVE).isEnabled = false
            lifecycleScope.launch {
                val r = withContext(Dispatchers.IO) { runCatching { s.decifra(copia, p.editText!!.text.toString()) } }
                d.getButton(android.content.DialogInterface.BUTTON_POSITIVE).isEnabled = true
                r.onFailure { p.error = it.message }.onSuccess {
                    d.dismiss()
                    startActivity(Intent(this@SincronizzazioneActivity, BackupRestoreProgressActivity::class.java).putExtra(BackupRestoreProgressActivity.EXTRA_URI, Uri.fromFile(it)).putExtra(BackupRestoreProgressActivity.EXTRA_ACTION, "import"))
                }
            }
        }
    }

    companion object {
        private const val ATTESA = "attesa_ortix"

        internal fun aspettoOrtix(v: VistaOrtix?, m: Mattoni): Pair<Int, Int> = when (v?.takeIf { it.pronto }?.codice) {
            Codici.AGGIORNATA -> R.drawable.ic_check_circle to m.verde
            Codici.IN_CORSO -> R.drawable.ic_sync to m.tenue
            Codici.SPENTO, Codici.ERRORE -> R.drawable.ic_sync_disabled to m.errore
            Codici.COLLEGATA, Codici.ATTESA -> R.drawable.ic_link to m.tenue
            else -> R.drawable.ic_link_off to m.tenue
        }

        /** Syncthing-Fork, il suo vecchio identificativo e l'app originale non più aggiornata. */
        private val APP = listOf("com.github.catfriend1.syncthingfork", "com.github.catfriend1.syncthingandroid", "com.nutomic.syncthingandroid")

        internal fun aspettoSyncthing(v: StVista?, m: Mattoni): Pair<Int, Int> = when (v?.stato) {
            StStato.AGGIORNATA -> R.drawable.ic_check_circle to m.verde
            StStato.IN_CORSO -> R.drawable.ic_sync to m.tenue
            StStato.FORSE -> R.drawable.ic_help_outline to m.tenue
            StStato.SPENTO -> R.drawable.ic_sync_disabled to m.errore
            StStato.COLLEGATA -> R.drawable.ic_link to m.tenue
            else -> R.drawable.ic_link_off to m.tenue
        }
    }
}
