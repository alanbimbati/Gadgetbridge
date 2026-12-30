/*  Copyright (C) 2026 Alan Bimbati

    This file is part of Ortix Smartwatch, a modified version of Gadgetbridge.

    Ortix Smartwatch is free software: you can redistribute it and/or modify
    it under the terms of the GNU Affero General Public License as published
    by the Free Software Foundation, either version 3 of the License, or
    (at your option) any later version. It comes WITHOUT ANY WARRANTY.
    See <https://www.gnu.org/licenses/>. */
package it.ortix.smartwatch.sync

import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.Build
import androidx.core.content.edit
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import nodomain.freeyourgadget.gadgetbridge.GBApplication
import nodomain.freeyourgadget.gadgetbridge.database.DBHelper
import nodomain.freeyourgadget.gadgetbridge.devices.DeviceManager
import nodomain.freeyourgadget.gadgetbridge.entities.DeviceDao
import nodomain.freeyourgadget.gadgetbridge.impl.GBDevice
import nodomain.freeyourgadget.gadgetbridge.model.DailyTotals
import nodomain.freeyourgadget.gadgetbridge.util.DeviceHelper
import nodomain.freeyourgadget.gadgetbridge.util.FileUtils
import nodomain.freeyourgadget.gadgetbridge.util.backup.ZipBackupCallback
import nodomain.freeyourgadget.gadgetbridge.util.backup.ZipBackupExportJob
import org.json.JSONArray
import org.slf4j.LoggerFactory
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.security.SecureRandom
import java.time.LocalDate
import java.time.ZoneId
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.locks.ReentrantLock
import java.util.zip.ZipInputStream
import kotlin.concurrent.withLock

/** Il database vero dell'app, con i suoi blocchi. */
class BancaApp : BancaDati {
    override fun <T> leggi(f: (SQLiteDatabase) -> T): T = GBApplication.acquireDbReadOnly().use { f(it.database) }
    // Le righe entrano senza passare da greenDAO: ciò che tiene in memoria non vale più.
    override fun <T> scrivi(f: (SQLiteDatabase) -> T): T = GBApplication.acquireDB().use { h -> try { f(h.database) } finally { h.daoSession.clear() } }
    override fun utente(): Long = GBApplication.acquireDB().use { DBHelper.getUser(it.daoSession).id!! }
}

class CopiaTrovata(val percorso: String, val telefono: String, val nome: String, val dimensione: Long, val modificato: Long)

/** Impostazioni e operazioni della sincronizzazione. Spenta finché non la si accende. */
class Sincro(private val context: Context) {
    private val prefs = context.getSharedPreferences("ortix_sync", Context.MODE_PRIVATE)
    val segreti = Segreti(context)

    val accesa get() = prefs.getBoolean("accesa", false) && cartella != null
    val cartella: Uri? get() = prefs.getString("cartella", null)?.let(Uri::parse)
    val ultima get() = prefs.getLong("ultima", 0)
    val errore: String? get() = prefs.getString("errore", null)
    val messaggio: String? get() = prefs.getString("messaggio", null)
    val ultimaCopia get() = prefs.getLong("ultima_copia", 0)
    val erroreCopia: String? get() = prefs.getString("errore_copia", null)
    val copieAttive get() = segreti.ha(Segreti.COPIA)

    /** Il nome della cartella di questo telefono: modello più sei caratteri a caso, mai uguale su due telefoni. */
    val telefono: String get() = prefs.getString("telefono", null) ?: run {
        val caso = ByteArray(3).also { SecureRandom().nextBytes(it) }.esadecimale()
        "${Nomi.sicuro(Build.MODEL.replace(' ', '-')).take(24)}-$caso".also { prefs.edit(commit = true) { putString("telefono", it) } }
    }

    /** La cartella è quella assegnata da Ortix, raggiunta con l'accesso che dà lui. */
    val conOrtix get() = Ortix.nostra(cartella)

    fun collegamento(): Collegamento = cartella?.let { if (Ortix.nostra(it)) CollegamentoOrtix(context, it, prefs) else CollegamentoDiretto(context, it, segreti::syncthing) } ?: throw CartellaPersa("Nessuna cartella scelta.")

    /** Dopo la conferma in Ortix. I file della cartella di prima restano dove sono. Falso se l'accesso non c'è. */
    fun usaOrtix(v: VistaOrtix): Boolean {
        val uri = v.uri?.takeIf { v.assegnata && Ortix.nostra(it) && Ortix.tieni(context, it) } ?: return false
        scegli(uri)
        prefs.edit { putString(CollegamentoOrtix.PERCORSO, v.percorso) }
        return true
    }

    fun scegli(uri: Uri) {
        val r = context.contentResolver
        r.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        val prima = cartella
        if (prima != null && prima != uri) runCatching { r.releasePersistableUriPermission(prima, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
        if (prima != uri) Stato(context).use { it.cambiaCartella() }
        prefs.edit { putString("cartella", uri.toString()); putBoolean("accesa", true); remove("errore"); remove("messaggio"); remove("ultima"); remove("recenti"); remove("copia"); if (prima != uri) remove(CollegamentoOrtix.PERCORSO) }
        SyncWorker.programma(context)
    }

    /** I file già scritti restano dove sono. */
    fun spegni() { prefs.edit { putBoolean("accesa", false) }; SyncWorker.programma(context) }

    fun esegui(completo: Boolean = false, tutto: Boolean = false, fermati: () -> Boolean = { false }): Esito = BLOCCO.withLock {
        try {
            val l = collegamento()
            // In Ortix la cartella dell'app può essere cambiata: dietro lo stesso accesso ce n'è un'altra.
            if (l is CollegamentoOrtix && l.aggiorna()) Stato(context).use { it.cambiaCartella() }
            val c = l.cartella()
            val lunga = System.currentTimeMillis() - prefs.getLong("ultima_completa", 0) > SETTIMANA
            val e = Stato(context).use { stato ->
                Motore(BancaApp(), c, stato, telefono, File(FileUtils.getExternalFilesDir(), "ortix-sync"), fermati = fermati, riepilogo = Riepilogo(context)).esegui(completo || lunga, tutto)
            }
            prefs.edit {
                putString("messaggio", descrivi(e)); remove("errore")
                putString("recenti", JSONArray(e.recenti).toString())
                if (!e.interrotto) { putLong("ultima", System.currentTimeMillis()); if (completo || lunga) putLong("ultima_completa", System.currentTimeMillis()) }
            }
            if (e.aggiunte > 0 || e.corrette > 0 || e.orologiNuovi > 0) avvisa(e.orologiNuovi > 0)
            e
        } catch (e: Exception) {
            LOG.error("Sincronizzazione non riuscita", e)
            prefs.edit { putString("errore", if (e is CartellaPersa) e.message else "Non è riuscita: ${e.message ?: e.javaClass.simpleName}") }
            throw e
        }
    }

    private fun descrivi(e: Esito) = listOfNotNull(
        if (e.aggiunte > 0) "${e.aggiunte} ${if (e.aggiunte == 1) "misura aggiunta" else "misure aggiunte"} da altri telefoni." else null,
        if (e.corrette > 0) "${e.corrette} ${if (e.corrette == 1) "misura completata" else "misure completate"} dal telefono che le aveva mandate." else null,
        if (e.fileScritti > 0) "${e.fileScritti} ${if (e.fileScritti == 1) "giorno scritto" else "giorni scritti"} nella cartella." else "Nessun giorno da scrivere.",
        if (e.conflittiUniti > 0) "Copie in conflitto unite: ${e.conflittiUniti}." else null,
        if (e.inAttesa > 0) "In attesa di altri file: ${e.inAttesa}. Si riprova al prossimo giro." else null,
        if (e.rotti.isNotEmpty()) "File incompleti o modificati, non usati: ${e.rotti.size}. Il primo è ${e.rotti.first().substringAfterLast('/')}." else null,
        if (e.interrotto) "Interrotta: riprende al prossimo giro." else null,
    ).joinToString("\n")

    private fun avvisa(orologi: Boolean) {
        val b = LocalBroadcastManager.getInstance(context)
        if (orologi) b.sendBroadcast(Intent(DeviceManager.ACTION_REFRESH_DEVICELIST))
        for (d in GBApplication.app().deviceManager.devices) b.sendBroadcast(Intent(GBApplication.ACTION_NEW_DATA).putExtra(GBDevice.EXTRA_DEVICE, d).putExtra(NOSTRO, true))
    }

    // ---------- copia completa ----------

    private val temporanei get() = File(context.cacheDir, "ortix-copie")

    /** Resti in chiaro di una copia o di un ripristino interrotti. */
    fun pulisci() { temporanei.deleteRecursively() }

    fun impostaPassword(password: String) = segreti.salva(Segreti.COPIA, Cifra.chiave(password).byte())
    fun togliPassword() = segreti.togli(Segreti.COPIA)

    fun copiaScaduta() = accesa && copieAttive && System.currentTimeMillis() - ultimaCopia > SETTIMANA

    /** Zip di Gadgetbridge nella memoria privata, cifrato, riaperto per prova e solo allora scritto nella cartella. */
    fun copia(fermati: () -> Boolean = { false }) = BLOCCO.withLock {
        try {
            val chiave = segreti.leggi(Segreti.COPIA)?.let(Cifra.Chiave::da) ?: throw IOException("La password delle copie non è più leggibile su questo telefono: impostala di nuovo.")
            val c = collegamento().cartella()
            pulisci(); temporanei.mkdirs()
            val zip = File(temporanei, "copia.zip"); val cifrato = File(temporanei, "copia.cifrata")
            var errore: String? = "interrotta"
            ZipBackupExportJob(context, object : ZipBackupCallback {
                override fun onProgress(progress: Int, message: String?) = Unit
                override fun onSuccess(warnings: String?) { errore = null }
                override fun onFailure(errorMessage: String?) { errore = errorMessage ?: "errore sconosciuto" }
                override fun onConfirmationRequired(message: String) = Unit
            }, Uri.fromFile(zip)).run()
            errore?.let { throw IOException("Lo zip non è riuscito: $it") }
            if (fermati()) throw IOException("Interrotta.")
            FileInputStream(zip).use { i -> cifrato.outputStream().use { o -> Cifra.chiudi(chiave, i, o) } }
            zip.delete()
            FileInputStream(cifrato).use { i -> zip.outputStream().use { o -> Cifra.apri(null, i, o, chiave) } }
            if (!eZip(zip)) throw IOException("La copia riaperta per prova non è completa.")
            zip.delete()
            val dove = "$COPIE/$telefono"
            val nome = "copia-${LocalDate.now()}$ESTENSIONE"
            c.scriviSicuro("$dove/$nome", FileInputStream(cifrato).use(::sha256)) { FileInputStream(cifrato) }
            // Restano le ultime due. Si toglie solo ciò che ha scritto questo telefono.
            val mie = c.elenco(dove)
            mie.filter { it.nome.endsWith(ESTENSIONE) && !Nomi.conflitto(it.nome) }.sortedByDescending { it.nome }.drop(2).forEach { c.cancella("$dove/${it.nome}") }
            mie.filter { Nomi.conflitto(it.nome) || Nomi.nostroTemporaneo(it.nome) }.forEach { c.cancella("$dove/${it.nome}") }
            prefs.edit { putLong("ultima_copia", System.currentTimeMillis()); putString("copia", "$dove/$nome"); remove("errore_copia") }
        } catch (e: Exception) {
            LOG.error("Copia completa non riuscita", e)
            prefs.edit { putString("errore_copia", e.message ?: e.javaClass.simpleName) }
            throw e
        } finally { pulisci() }
    }

    private fun eZip(f: File) = runCatching { ZipInputStream(f.inputStream().buffered()).use { z ->
        val nomi = HashSet<String>(); val b = ByteArray(65536)
        while (true) { nomi += (z.nextEntry ?: break).name; while (z.read(b) >= 0) Unit }
        "gadgetbridge.json" in nomi && "database/Gadgetbridge" in nomi
    } }.getOrDefault(false)

    fun copie(): List<CopiaTrovata> {
        val c = collegamento().cartella()
        return c.elenco(COPIE).filter { it.cartella && !it.nome.startsWith(".") }.flatMap { t ->
            c.elenco("$COPIE/${t.nome}").filter { !it.cartella && it.nome.endsWith(ESTENSIONE) && !it.nome.startsWith(".") }.map { CopiaTrovata("$COPIE/${t.nome}/${it.nome}", t.nome, it.nome, it.dimensione, it.modificato) }
        }.sortedByDescending { it.modificato }
    }

    /** Lo zip in chiaro, nella memoria privata dell'app: si cancella al prossimo avvio. */
    fun decifra(copia: CopiaTrovata, password: String): File = BLOCCO.withLock {
        pulisci(); temporanei.mkdirs()
        val f = File(temporanei, "ripristino.zip")
        try {
            (collegamento().cartella().apri(copia.percorso) ?: throw IOException("La copia non c'è più.")).buffered().use { i -> f.outputStream().use { o -> Cifra.apri(password, i, o) } }
            if (!eZip(f)) throw IOException("La copia è incompleta.")
            return f
        } catch (e: Exception) { pulisci(); throw if (e is java.io.EOFException) IOException("La copia è incompleta.") else e }
    }

    // ---------- Syncthing ----------

    fun segnali(): Segnali = runCatching { collegamento().segnali() }.getOrDefault(Segnali())

    fun vista(): StVista {
        val l = runCatching { collegamento() }.getOrNull() ?: return StVista()
        val c = runCatching { l.cartella() }.getOrNull() ?: return StVista()
        val percorsi = prefs.getString("recenti", null)?.let { a -> JSONArray(a).let { j -> List(j.length()) { j.getString(it) } } }.orEmpty() + listOfNotNull(prefs.getString("copia", null))
        val elenchi = HashMap<String, List<Voce>>()
        val recenti = percorsi.mapNotNull { p -> elenchi.getOrPut(p.substringBeforeLast('/')) { c.elenco(p.substringBeforeLast('/')) }.firstOrNull { it.nome == p.substringAfterLast('/') }?.let { Recente(p, it.dimensione, it.modificato) } }
        return l.stato(recenti)
    }

    /** Null se la chiave va bene, altrimenti il motivo. */
    fun collega(testo: String, porta: Int): String? {
        val k = Syncthing.cleanKey(testo) ?: return "Non sembra una chiave: copiala per intero da Syncthing."
        return try { segreti.salvaSyncthing(StClient.link(porta, k)); null }
        catch (_: WrongKey) { "Syncthing non accetta questa chiave." }
        catch (_: IOException) { "Syncthing non risponde su questo telefono, porta $porta. Controlla che sia in esecuzione." }
    }

    companion object {
        private val LOG = LoggerFactory.getLogger(Sincro::class.java)
        /** Un solo giro alla volta, anche fra lavoro periodico e pulsante. */
        private val BLOCCO = ReentrantLock()
        private const val SETTIMANA = 7 * 86_400_000L
        const val COPIE = "copie"
        const val ESTENSIONE = ".ortixcopia"
        const val NOSTRO = "ortix_sync"

        /** Il database è stato sostituito o svuotato: si rilegge tutto prima di scrivere. */
        @JvmStatic fun databaseCambiato(context: Context) {
            runCatching { if (context.getDatabasePath(Stato.NOME).exists()) Stato(context).use { it.azzera() } }.onFailure { LOG.error("Stato non azzerato", it) }
        }
    }
}

/** Una riga al giorno per chi vuole solo guardare i numeri. Qui i giorni sono quelli del telefono. */
class Riepilogo(private val context: Context) : (Orologio, Set<Long>, Map<String, String>) -> Map<String, String> {
    override fun invoke(o: Orologio, giorni: Set<Long>, prima: Map<String, String>): Map<String, String> {
        val righe = java.util.TreeMap<LocalDate, String>()
        for (t in prima.values) for (l in t.lineSequence().drop(1)) runCatching { LocalDate.parse(l.substringBefore(',')) }.getOrNull()?.let { righe[it] = l }
        for (g in giorni) { val d = LocalDate.ofEpochDay(g); val r = runCatching { riga(o, d) }.onFailure { LOG.error("Riepilogo non riuscito per {}", d, it) }.getOrNull(); if (r != null) righe[d] = r else righe.remove(d) }
        return righe.entries.groupBy { it.key.year }.map { (a, r) -> "riepilogo-$a.csv" to r.joinToString("\n", "$TESTA\n", "\n") { it.value } }.toMap()
    }

    private fun riga(o: Orologio, d: LocalDate): String? = GBApplication.acquireDbReadOnly().use { h ->
        val dev = h.daoSession.deviceDao.queryBuilder().where(DeviceDao.Properties.Identifier.eq(o.indirizzo)).list().firstOrNull()?.let(DeviceHelper.getInstance()::toGBDevice) ?: return null
        val zona = ZoneId.systemDefault()
        val da = d.atStartOfDay(zona).toInstant(); val a = d.plusDays(1).atStartOfDay(zona).toInstant()
        val cal = Calendar.getInstance().apply { timeInMillis = da.toEpochMilli() + 12 * 3_600_000L }
        val campioni = DailyTotals.getSamples(h, dev, da.epochSecond.toInt(), a.epochSecond.toInt() - 1)
        // Sommati qui: i totali di Gadgetbridge scartano i passi di un giorno con un campione solo.
        val passi = campioni.sumOf { it.steps.coerceAtLeast(0).toLong() }
        val b = campioni.map { it.heartRate }.filter { it in 25..249 }
        val sonno = runCatching { DailyTotals.getDailyTotalsForDevice(dev, cal, h).sleep }.onFailure { LOG.error("Sonno non letto per {}", d, it) }.getOrDefault(0L).coerceAtLeast(0)
        val s = runCatching { dev.deviceCoordinator.getSpo2SampleProvider(dev, h.daoSession)?.getAllSamples(da.toEpochMilli(), a.toEpochMilli() - 1)?.map { it.spo2 }?.filter { it in 50..100 } }.getOrNull().orEmpty()
        if (passi <= 0 && sonno <= 0 && b.isEmpty() && s.isEmpty()) return null
        listOf(d, passi, b.minOrNull() ?: "", if (b.isEmpty()) "" else Math.round(b.average()), b.maxOrNull() ?: "", if (s.isEmpty()) "" else String.format(Locale.ROOT, "%.1f", s.average()), sonno).joinToString(",")
    }

    private companion object { val LOG = LoggerFactory.getLogger(Riepilogo::class.java); const val TESTA = "data,passi,battito_minimo,battito_medio,battito_massimo,ossigeno_medio,minuti_di_sonno" }
}
