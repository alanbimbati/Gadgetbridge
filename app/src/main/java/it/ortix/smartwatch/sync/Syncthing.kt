/*  Copyright (C) 2026 Alan Bimbati

    This file is part of Ortix Smartwatch, a modified version of Gadgetbridge.

    Ortix Smartwatch is free software: you can redistribute it and/or modify
    it under the terms of the GNU Affero General Public License as published
    by the Free Software Foundation, either version 3 of the License, or
    (at your option) any later version. It comes WITHOUT ANY WARRANTY.
    See <https://www.gnu.org/licenses/>. */
package it.ortix.smartwatch.sync

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.zip.ZipInputStream
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager
import kotlin.math.abs

/** Gli stati, con le stesse parole in tutte le app Ortix. Solo [AGGIORNATA] può essere verde. */
enum class StStato(val testo: String) {
    NESSUNO("Non collegata"),
    COLLEGATA("Collegata a Syncthing"),
    IN_CORSO("In sincronizzazione"),
    AGGIORNATA("Aggiornata su"),
    FORSE("Forse su"),
    SPENTO("Syncthing spento o non raggiungibile"),
}

/** Ciò che l'app può dire, e da che cosa lo sa. [confermato]: lo ha detto Syncthing. */
data class StVista(
    val stato: StStato = StStato.NESSUNO,
    val dispositivi: List<String> = emptyList(),
    val dettagli: List<String> = emptyList(),
    val segnale: Boolean = false,
    val confermato: Boolean = false,
    val chiaveDaRifare: Boolean = false,
    /** Su quanti file di questo telefono è stata chiesta conferma. */
    val controllati: Int = 0,
) {
    val titolo get() = when (stato) {
        StStato.AGGIORNATA -> "${stato.testo} ${dispositivi.joinToString(", ")}"
        StStato.FORSE -> "${stato.testo} ${dispositivi.joinToString(", ")}: da controllare"
        else -> stato.testo
    }
    /** Accanto a tutto ciò che dà dei file per arrivati. */
    val avviso get() = IGNORATI.takeIf { stato == StStato.AGGIORNATA || stato == StStato.FORSE }

    companion object {
        const val IGNORATI = "Se l'altro dispositivo ignora un file, Syncthing non lo segnala: lì il file potrebbe non esserci."
    }
}

/** Ciò che si vede nella cartella senza chiedere nulla a Syncthing. [sopra]: il segnale è in una cartella superiore. */
data class Segnali(val segnale: Boolean = false, val sopra: Boolean = false, val idCartella: String? = null, val versioni: Boolean = false) {
    companion object {
        const val SEGNALE = ".stfolder"
        const val VERSIONI = ".stversions"

        fun idCartella(testo: String): String? =
            testo.lineSequence().firstOrNull { it.startsWith("folderID:") }?.substringAfter(':')?.trim()?.takeIf { it.isNotEmpty() }

        /** Cerca il segnale sopra [cartella], fino a [cima] compresa. Android può nasconderlo: non trovarlo non prova che manchi. */
        fun sopra(cartella: File, cima: File): Boolean {
            var f = cartella
            while (f != cima) {
                f = f.parentFile ?: return false
                if (runCatching { File(f, SEGNALE).exists() }.getOrDefault(false)) return true
            }
            return false
        }
    }
}

/** Un file scritto da questo telefono, da confrontare con quello che Syncthing conosce. */
class Recente(val percorso: String, val dimensione: Long, val modificato: Long)

/** Come raggiungere Syncthing su questo telefono. La chiave non compare mai in [toString]. */
class StLink(val https: Boolean, val port: Int, val certificate: String?, val key: String) {
    override fun toString() = "StLink(porta $port)"
}

class WrongKey : IOException("Chiave non accettata")
class NewCertificate : IOException("Certificato diverso da quello conosciuto")

/** Letture dall'API di Syncthing su 127.0.0.1. Nessun'altra destinazione, nessuna scrittura, nessuna redirezione. */
class StClient(private val https: Boolean, private val port: Int, private val certificate: String?, private val key: String?) {
    constructor(l: StLink) : this(l.https, l.port, l.certificate, l.key)

    var seen: String? = null; private set

    /** Null se l'oggetto non esiste (404). */
    private fun get(path: String, vararg query: Pair<String, String>): String? {
        val q = query.joinToString("&") { (k, v) -> k + "=" + URLEncoder.encode(v, "UTF-8") }
        val url = URL(if (https) "https" else "http", HOST, port, "/rest/$path" + if (q.isEmpty()) "" else "?$q")
        val c = url.openConnection(Proxy.NO_PROXY) as HttpURLConnection
        var changed = false
        try {
            c.connectTimeout = 2000; c.readTimeout = 5000
            c.instanceFollowRedirects = false; c.useCaches = false
            if (c is HttpsURLConnection) {
                // Il certificato di Syncthing è autofirmato: vale la sua impronta, non un'autorità.
                val trust = object : X509TrustManager {
                    override fun checkClientTrusted(chain: Array<X509Certificate>, type: String) = throw CertificateException()
                    override fun checkServerTrusted(chain: Array<X509Certificate>, type: String) {
                        val print = MessageDigest.getInstance("SHA-256").digest(chain[0].encoded).joinToString("") { "%02x".format(it) }
                        seen = print
                        // Con la chiave in mano serve un'impronta già nota; senza chiave si guarda soltanto.
                        if (if (certificate == null) key != null else certificate != print) { changed = true; throw CertificateException("impronta diversa") }
                    }
                    override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
                }
                c.sslSocketFactory = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }.socketFactory
                c.setHostnameVerifier { _, _ -> true }
            }
            if (key != null) c.setRequestProperty("X-API-Key", key)
            return when (val code = c.responseCode) {
                200 -> c.inputStream.use { it.readUpTo(MAX) }.toString(Charsets.UTF_8)
                401, 403 -> throw WrongKey()
                404 -> null
                else -> throw IOException("Risposta $code")
            }
        } catch (e: IOException) {
            throw if (changed) NewCertificate() else e
        } finally {
            c.disconnect()
        }
    }

    private fun obj(path: String, vararg q: Pair<String, String>) = parse(path, *q) as? JSONObject
    private fun list(path: String) = (parse(path) as? JSONArray)?.let { a -> List(a.length()) { a.getJSONObject(it) } } ?: throw IOException("Risposta inattesa")
    private fun parse(path: String, vararg q: Pair<String, String>): Any? = try {
        get(path, *q)?.let { JSONTokener(it).nextValue() }
    } catch (_: org.json.JSONException) { throw IOException("Risposta inattesa") }

    fun alive() = obj("noauth/health")?.optString("status") == "OK"
    fun me() = obj("system/status")?.optString("myID")?.ifEmpty { null } ?: throw IOException("Risposta inattesa")
    fun folders() = list("config/folders")
    fun devices() = list("config/devices").associate { it.getString("deviceID") to it.optString("name").ifEmpty { it.getString("deviceID").take(7) } }
    fun connected() = obj("system/connections")?.optJSONObject("connections")?.let { c -> c.keys().asSequence().filter { c.getJSONObject(it).optBoolean("connected") }.toSet() } ?: emptySet()
    fun version() = obj("system/version")?.optString("version").orEmpty()
    fun status(folder: String) = obj("db/status", "folder" to folder) ?: throw IOException("Risposta inattesa")
    fun completion(folder: String, device: String) = obj("db/completion", "folder" to folder, "device" to device)
    fun file(folder: String, path: String) = obj("db/file", "folder" to folder, "file" to path)

    companion object {
        const val HOST = "127.0.0.1"
        const val PORT = 8384
        private const val MAX = 8 shl 20

        /** Primo contatto, senza chiave: trova Syncthing e ne annota il certificato. Poi prova la chiave. */
        fun link(port: Int, key: String): StLink {
            val link = try {
                val c = StClient(true, port, null, null)
                if (!c.alive()) throw IOException("Non è Syncthing")
                StLink(true, port, c.seen, key)
            } catch (e: ConnectException) {
                throw e
            } catch (_: IOException) {
                if (!StClient(false, port, null, null).alive()) throw IOException("Non è Syncthing")
                StLink(false, port, null, key)
            }
            StClient(link).me()
            return link
        }
    }
}

private fun InputStream.readUpTo(max: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(16384)
    while (true) {
        val n = read(buffer)
        if (n < 0) return out.toByteArray()
        out.write(buffer, 0, n)
        if (out.size() > max) throw IOException("Contenuto troppo grande")
    }
}

object Syncthing {
    /** Una chiave API plausibile, ripulita dagli spazi della copia. */
    fun cleanKey(text: String): String? = text.trim().takeIf { t -> t.length in 8..256 && t.all { it in '!'..'~' } }

    /** Lo stesso posto può essere scritto in più modi: `/sdcard` è la memoria interna. */
    fun normal(path: String): String {
        var p = path.trimEnd('/')
        for (alias in listOf("/sdcard", "/mnt/sdcard", "/storage/self/primary", "/storage/emulated/legacy"))
            if (p == alias || p.startsWith("$alias/")) p = "/storage/emulated/0" + p.removePrefix(alias)
        return p
    }

    /** La cartella di Syncthing che contiene [path], e il percorso di [path] al suo interno. */
    private fun match(folders: List<JSONObject>, path: String?, id: String?): Pair<JSONObject, String>? {
        if (path == null) return folders.firstOrNull { id != null && it.getString("id") == id }?.let { it to "" }
        val p = normal(path)
        return folders.map { it to normal(it.optString("path")) }
            .filter { (_, f) -> f.isNotEmpty() && (p.equals(f, true) || p.startsWith("$f/", true)) }
            .maxByOrNull { it.second.length }
            ?.let { (o, f) -> o to p.drop(f.length).trimStart('/').let { r -> if (r.isEmpty()) "" else "$r/" } }
    }

    /** Prima della 2.2 `availability` elenca anche chi ignora il file e non ce l'ha. Una versione non riconosciuta vale come vecchia. */
    fun affidabile(versione: String): Boolean {
        val m = Regex("""^v?(\d+)\.(\d+)""").find(versione) ?: return false
        val (a, b) = m.destructured
        return a.toInt() > 2 || (a.toInt() == 2 && b.toInt() >= 2)
    }

    /** Syncthing conosce proprio la versione che è sul disco, ed è quella attuale. */
    private fun attuale(r: Recente, f: JSONObject): Boolean {
        val qui = f.optJSONObject("local") ?: return false
        if (qui.optBoolean("deleted") || qui.optBoolean("ignored") || qui.optBoolean("invalid") || qui.optLong("size") != r.dimensione) return false
        val versione = qui.optJSONArray("version")?.toString() ?: return false
        if (versione == "[]" || versione != f.optJSONObject("global")?.optJSONArray("version")?.toString()) return false
        val quando = runCatching { java.time.OffsetDateTime.parse(qui.getString("modified")).toInstant().toEpochMilli() }.getOrNull() ?: return false
        return abs(quando - r.modificato) <= 2000
    }

    private fun mancano(n: Int) = if (n == 1) "manca 1 elemento" else "mancano $n elementi"

    /** Lo stato da mostrare. Senza [link] non si usa la rete. */
    fun controlla(segnali: Segnali, percorso: String?, recenti: List<Recente>, link: StLink?, adesso: Long = System.currentTimeMillis()): StVista {
        val base = StVista(if (segnali.segnale) StStato.COLLEGATA else StStato.NESSUNO, segnale = segnali.segnale)
        if (link == null) return base
        return try {
            chiedi(StClient(link), segnali, percorso, recenti, adesso).copy(segnale = segnali.segnale, confermato = true)
        } catch (_: WrongKey) {
            base.copy(dettagli = listOf("Syncthing non accetta la chiave. Copiala di nuovo: cambia se Syncthing viene reinstallato."), chiaveDaRifare = true)
        } catch (_: NewCertificate) {
            base.copy(dettagli = listOf("Syncthing si presenta con un certificato diverso, quindi la chiave non è stata inviata. Se l'hai reinstallato, inserisci di nuovo la chiave."), chiaveDaRifare = true)
        } catch (_: IOException) {
            base.copy(stato = StStato.SPENTO)
        } catch (_: org.json.JSONException) {
            base.copy(stato = StStato.SPENTO)
        }
    }

    private fun chiedi(c: StClient, segnali: Segnali, percorso: String?, recenti: List<Recente>, adesso: Long): StVista {
        val (cartella, dentro) = match(c.folders(), percorso, segnali.idCartella) ?: return StVista(StStato.NESSUNO, dettagli = listOf(
            if (segnali.segnale) "Syncthing è attivo ma non ha questa cartella: il segnale può essere rimasto da un collegamento precedente." else "Syncthing è attivo ma non ha questa cartella."))
        fun collegata(vararg d: String) = StVista(StStato.COLLEGATA, dettagli = d.toList())
        if (cartella.optBoolean("paused")) return collegata("In Syncthing questa cartella è in pausa.")
        val id = cartella.getString("id")
        val io = c.me()
        val altri = cartella.getJSONArray("devices").let { a -> List(a.length()) { a.getJSONObject(it).getString("deviceID") } } - io
        if (altri.isEmpty()) return collegata("In Syncthing non è condivisa con nessun altro dispositivo.")
        val nomi = c.devices()
        val stato = c.status(id)
        val errore = stato.optString("error").ifEmpty { stato.optString("watchError") }
        if (stato.optString("state") == "error" || errore.isNotEmpty()) return collegata("Syncthing segnala un errore su questa cartella: $errore")
        val connessi = c.connected()
        val note = ArrayList<String>()
        if (cartella.optString("type") == "receiveonly") note += "In Syncthing questa cartella è in sola ricezione: i dati scritti qui non partono."
        val inArrivo = stato.optInt("needTotalItems")
        if (inArrivo > 0) note += "Su questo telefono: ${mancano(inArrivo)}."

        // La conferma viene solo da db/file, sui file scritti da questo telefono. Le percentuali servono a spiegare, non a confermare.
        var sconosciuti = 0; var appenaScritti = 0
        val hanno = altri.associateWith { 0 }.toMutableMap()
        for (r in recenti) {
            val f = c.file(id, dentro + r.percorso)
            if (f == null || !attuale(r, f)) { if (adesso - r.modificato < 120_000) appenaScritti++ else sconosciuti++; continue }
            val a = f.optJSONArray("availability") ?: continue
            for (i in 0 until a.length()) a.getJSONObject(i).let { if (!it.optBoolean("fromTemporary") && it.getString("id") in hanno) hanno.merge(it.getString("id"), 1, Int::plus) }
        }
        val tutti = altri.filter { recenti.isNotEmpty() && hanno[it] == recenti.size }
        var inInvio = false
        val completi = ArrayList<String>()
        for (d in altri) {
            val nome = nomi[d] ?: d.take(7)
            val r = c.completion(id, d)
            val mancanti = r?.let { it.optInt("needItems") + it.optInt("needDeletes") } ?: -1
            if (d in tutti && mancanti == 0) { completi += nome; continue }
            note += when {
                r == null || r.optString("remoteState") == "notSharing" -> "$nome: non ha ancora accettato la cartella."
                r.optString("remoteState") == "paused" -> "$nome: cartella in pausa."
                d !in connessi && mancanti == 0 -> "$nome: non connesso. L'ultima volta non gli mancava nulla, ora non si può sapere."
                d !in connessi -> "$nome: non connesso."
                mancanti > 0 -> { inInvio = true; "$nome: ${mancano(mancanti)}." }
                recenti.isEmpty() -> "$nome: connesso."
                else -> "$nome: connesso, ma non conferma di avere gli ultimi file."
            }
        }
        val quali = if (recenti.size == 1) "sull'ultimo file scritto da questo telefono" else "sugli ultimi ${recenti.size} file scritti da questo telefono"
        val v = StVista(controllati = recenti.size)
        return when {
            appenaScritti > 0 -> v.copy(stato = StStato.IN_CORSO, dettagli = listOf("Syncthing deve ancora leggere gli ultimi file.") + note)
            sconosciuti > 0 -> v.copy(stato = StStato.COLLEGATA, dettagli = listOf("Syncthing non conosce l'ultima versione di alcuni file: forse sono esclusi da un filtro o la cartella non è ancora stata controllata.") + note)
            inInvio || (inArrivo > 0 && altri.any { it in connessi }) -> v.copy(stato = StStato.IN_CORSO, dettagli = note)
            completi.isEmpty() -> v.copy(stato = StStato.COLLEGATA, dettagli = note)
            affidabile(c.version()) -> v.copy(stato = StStato.AGGIORNATA, dispositivi = completi, dettagli = listOf("Conferma chiesta a Syncthing $quali.") + note)
            else -> v.copy(stato = StStato.FORSE, dispositivi = completi, dettagli = listOf("Syncthing dice di sì $quali, ma prima della versione 2.2 lo dice anche per chi li ignora. Aggiorna Syncthing su questo telefono o guarda sull'altro dispositivo.") + note)
        }
    }

    /** Solo la chiave API da un'esportazione scelta dall'utente. Il resto (chiavi private comprese) non viene né tenuto né mostrato. */
    fun keyFromExport(input: InputStream): String? {
        val s = input.buffered()
        s.mark(4)
        val zip = s.read() == 'P'.code && s.read() == 'K'.code
        s.reset()
        val text = if (!zip) s.readUpTo(4 shl 20) else ZipInputStream(s).use { z ->
            generateSequence { z.nextEntry }.firstOrNull { it.name.substringAfterLast('/') == "config.xml" }?.let { z.readUpTo(4 shl 20) }
        }
        val gui = text?.toString(Charsets.UTF_8)?.let { Regex("<gui[ >].*?</gui>", RegexOption.DOT_MATCHES_ALL).find(it)?.value } ?: return null
        return Regex("<apikey>([^<]*)</apikey>").find(gui)?.groupValues?.get(1)?.let(::cleanKey)
    }
}
