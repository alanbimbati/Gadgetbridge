/*  Copyright (C) 2026 Alan Bimbati

    This file is part of Ortix Smartwatch, a modified version of Gadgetbridge.

    Ortix Smartwatch is free software: you can redistribute it and/or modify
    it under the terms of the GNU Affero General Public License as published
    by the Free Software Foundation, either version 3 of the License, or
    (at your option) any later version. It comes WITHOUT ANY WARRANTY.
    See <https://www.gnu.org/licenses/>. */
package it.ortix.smartwatch.sync

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteStatement
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.util.Locale

/** Accesso al database dell'app. Blocchi brevi, così l'orologio può continuare a scrivere. */
interface BancaDati {
    fun <T> leggi(f: (SQLiteDatabase) -> T): T
    fun <T> scrivi(f: (SQLiteDatabase) -> T): T
    fun utente(): Long
}

data class Orologio(val id: Long, val indirizzo: String, val nome: String, val produttore: String, val tipo: Int?, val nomeTipo: String, val modello: String?, val alias: String?)

data class Esito(
    val aggiunte: Int = 0, val corrette: Int = 0, val orologiNuovi: Int = 0, val fileLetti: Int = 0, val fileScritti: Int = 0,
    val rotti: List<String> = emptyList(), val inAttesa: Int = 0, val conflittiUniti: Int = 0, val interrotto: Boolean = false,
    /** File di questo telefono cambiati per ultimi: su questi si chiede conferma a Syncthing. */
    val recenti: List<String> = emptyList(),
)

/**
 * Unisce e scrive. Prima legge i file degli altri telefoni (e i propri, se cambiati da fuori), poi scrive i giorni
 * cambiati nella cartella di questo telefono. Aggiunge soltanto: ciò che è già nel database vince sempre. Unica
 * eccezione, le righe recenti arrivate da un altro telefono e mai cambiate qui: lo stesso telefono può correggerle,
 * perché un orologio manda anche valori parziali che completa più tardi.
 */
class Motore(
    private val banca: BancaDati,
    private val cartella: Cartella,
    private val stato: Stato,
    private val telefono: String,
    private val allegati: File,
    private val adesso: () -> Long = System::currentTimeMillis,
    private val fermati: () -> Boolean = { false },
    private val riepilogo: ((Orologio, Set<Long>, Map<String, String>) -> Map<String, String>)? = null,
) {
    private val mia = "$DATI/$telefono"
    private lateinit var tabelle: Map<String, Tabella>
    private var aggiunte = 0; private var corrette = 0; private var orologiNuovi = 0; private var letti = 0; private var scritti = 0
    private var inAttesa = 0; private var uniti = 0
    private val rotti = ArrayList<String>()
    private val recenti = ArrayList<Pair<Long, String>>()
    /** File propri cambiati da fuori: dopo averli letti si riscrivono, perché possono essere più vecchi del database. */
    private val daRifare = HashSet<String>()

    /** [completo]: ricontrolla ogni giorno e gli allegati. [tutto]: rilegge ogni file e riporta anche ciò che era stato cancellato qui. */
    fun esegui(completo: Boolean = false, tutto: Boolean = false): Esito {
        tabelle = banca.leggi(Tabelle::catalogo)
        if (tutto) stato.azzera()
        stato.togliRicevute(Formato.giornoDi(adesso(), true) - RIGUARDA - 1)
        segnaPresenti()
        val daTogliere = importa()
        if (!fermati()) esporta(completo || tutto, daTogliere)
        return Esito(aggiunte, corrette, orologiNuovi, letti, scritti, rotti, inAttesa, uniti, fermati(), recenti.sortedByDescending { it.first }.take(5).map { it.second })
    }

    // ---------- ciò che c'è ----------

    private fun orologi(): List<Orologio> = banca.leggi { db ->
        db.rawQuery("SELECT _id, IDENTIFIER, NAME, MANUFACTURER, TYPE, TYPE_NAME, MODEL, ALIAS FROM DEVICE ORDER BY IDENTIFIER", null).use { c ->
            buildList { while (c.moveToNext()) add(Orologio(c.getLong(0), c.getString(1), c.getString(2) ?: "", c.getString(3) ?: "", if (c.isNull(4)) null else c.getInt(4), c.getString(5) ?: "UNKNOWN", c.getString(6), c.getString(7))) }
        }
    }

    private fun chiaveOrologio(indirizzo: String) = Stato.OROLOGIO + indirizzo
    private fun chiaveRiga(t: Tabella, indirizzo: String, valori: List<Long>, volta: Int) = "${t.nome}|$indirizzo|${valori.joinToString("|")}|$volta"

    /** Ciò che adesso è qui e un giorno non ci sarà più è stato cancellato da chi usa l'app: non deve tornare. */
    private fun segnaPresenti() {
        for (o in orologi()) {
            val chiavi = arrayListOf(chiaveOrologio(o.indirizzo))
            banca.leggi { db ->
                for (t in tabelle.values) {
                    val n = t.numerata ?: continue
                    val volte = HashMap<List<Long>, Int>()
                    db.rawQuery("SELECT ${n.chiave.joinToString()} FROM ${t.nome} WHERE DEVICE_ID=${o.id} ORDER BY ${n.id}", null).use { c ->
                        while (c.moveToNext()) {
                            val v = n.chiave.indices.map(c::getLong)
                            chiavi += chiaveRiga(t, o.indirizzo, v, volte.merge(v, 1, Int::plus)!! - 1)
                        }
                    }
                }
            }
            stato.segnaNoti(chiavi)
        }
    }

    // ---------- lettura ----------

    /** Restituisce le copie in conflitto della propria cartella, da togliere solo dopo aver riscritto il file buono. */
    private fun importa(): List<String> {
        val daTogliere = ArrayList<String>()
        // Un orologio tolto da questo telefono non torna da solo; se lo si abbina di nuovo, la sua storia si rilegge.
        val presenti = orologi().map { it.indirizzo }.toSet()
        val tolti = stato.orologiNoti().filter { it !in presenti }
        for (o in tolti) stato.dimentica(o, "/${Nomi.sicuro(o)}/")
        val saltare = tolti.map(Nomi::sicuro).toSet()
        val telefoni = cartella.elenco(DATI).filter { it.cartella && !it.nome.startsWith(".") }.map { it.nome }
        for (tel in telefoni.sortedBy { it != telefono }) {
            for (oro in cartella.elenco("$DATI/$tel").filter { it.cartella && !it.nome.startsWith(".") && it.nome !in saltare }) {
                val base = "$DATI/$tel/${oro.nome}"
                val anni = cartella.elenco(base).filter { it.cartella && it.nome.length == 4 && it.nome.all(Char::isDigit) }
                for (anno in anni) for (v in cartella.elenco("$base/${anno.nome}").sortedBy { it.nome }) {
                    if (fermati()) return emptyList()
                    if (v.cartella || Nomi.giorno(v.nome) == null) continue
                    val percorso = "$base/${anno.nome}/${v.nome}"
                    val conflitto = Nomi.conflitto(v.nome)
                    val noto = stato.file(percorso)
                    val gia = noto != null && noto.dimensione == v.dimensione && noto.modificato == v.modificato
                    if (gia || unisci(percorso, base, v)) { if (conflitto && tel == telefono) daTogliere += percorso }
                }
            }
        }
        return daTogliere
    }

    /** Vero se il file è stato letto per intero. Altrimenti il prossimo giro ci riprova. */
    private fun unisci(percorso: String, base: String, v: Voce): Boolean {
        if (v.dimensione > Formato.MASSIMO) { rotti += percorso; return false }
        val byte = cartella.apri(percorso)?.use { it.readBytes() } ?: return false
        val f = try { Formato.leggi(byte) } catch (_: FileRotto) { rotti += percorso; return false }
        if (Nomi.sicuro(f.orologio) != base.substringAfterLast('/') || Formato.numeroGiorno(f.giorno) == null) { rotti += percorso; return false }
        letti++
        val oro = trovaOrologio(f.orologio, base) ?: run { inAttesa++; return false }
        if (percorso.startsWith("$mia/")) daRifare += percorso
        val utente = banca.utente()
        val nuove = ArrayList<String>()
        val giorno = Formato.numeroGiorno(f.giorno)!!
        val altrui = !percorso.startsWith("$mia/") && !Nomi.conflitto(percorso) && giorno >= Formato.giornoDi(adesso(), true) - RIGUARDA
        ricevute = if (altrui) Ricevute(stato.ricevute(percorso)) else null
        var mancanti = 0
        // Gli allegati si copiano prima, fuori dal blocco del database.
        val pronti = HashMap<String, String?>()
        for (s in f.sezioni) for (r in s.righe) for (i in 0 until r.length()) {
            val nome = (r.opt(i) as? JSONObject)?.optString("allegato")?.ifEmpty { null } ?: continue
            if (nome !in pronti) pronti[nome] = allegato(base, nome)
        }
        banca.scrivi { db ->
            db.beginTransaction()
            try {
                val padri = HashMap<String, LongArray>()
                for (s in f.sezioni) {
                    val t = tabelle[s.tabella] ?: continue
                    if ((t.padre != null) != (s.padre != null)) continue
                    if (t.numerata != null) padri[t.nome] = unisciNumerate(db, t, s, oro, utente, pronti, nuove) { mancanti++ }
                    else unisciSemplici(db, t, s, oro, utente, if (t.padre == null) null else padri[t.padre] ?: continue)
                }
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
        }
        stato.segnaNoti(nuove)
        ricevute?.let { stato.segnaRicevute(percorso, giorno, it.adesso) }
        if (Nomi.conflitto(percorso)) uniti++
        inAttesa += mancanti
        if (mancanti > 0) return false
        stato.segnaFile(percorso, v, sha256(byte))
        return true
    }

    private fun trovaOrologio(indirizzo: String, base: String): Orologio? {
        orologi().firstOrNull { it.indirizzo == indirizzo }?.let { return it }
        val o = runCatching { cartella.apri("$base/$OROLOGIO")?.use { JSONObject(String(it.readBytes())) } }.getOrNull() ?: return null
        if (o.optString("id") != indirizzo || o.optString("tipo").isEmpty()) return null
        banca.scrivi { db ->
            db.execSQL("INSERT INTO DEVICE (NAME, MANUFACTURER, IDENTIFIER, TYPE, TYPE_NAME, MODEL, ALIAS) VALUES (?,?,?,?,?,?,?)", arrayOf<Any?>(
                o.optString("nome").ifEmpty { o.getString("tipo") }, o.optString("produttore"), indirizzo, if (o.has("numero_tipo")) o.getInt("numero_tipo") else 0, o.getString("tipo"),
                o.optString("modello").ifEmpty { null }, o.optString("alias").ifEmpty { null }))
        }
        orologiNuovi++
        stato.segnaNoti(listOf(chiaveOrologio(indirizzo)))
        return orologi().firstOrNull { it.indirizzo == indirizzo }
    }

    /** Il percorso locale dell'allegato, copiato se serve. Null se non è ancora arrivato o è incompleto. */
    private fun allegato(base: String, nome: String): String? {
        if (Nomi.sicuro(nome) != nome || nome.length < IMPRONTA + 2) return null
        val qui = File(File(allegati, base.substringAfterLast('/')), nome)
        fun buono(f: File) = f.isFile && FileInputStream(f).use(::sha256).startsWith(nome.take(IMPRONTA))
        if (buono(qui)) return qui.path
        val temp = File(qui.path + ".tmp")
        return try {
            qui.parentFile!!.mkdirs()
            (cartella.apri("$base/$ALLEGATI/$nome") ?: return null).use { i -> temp.outputStream().use { i.copyTo(it) } }
            if (buono(temp) && (!qui.exists() || qui.delete()) && temp.renameTo(qui)) qui.path else null
        } finally { temp.delete() }
    }

    private fun prepara(db: SQLiteDatabase, t: Tabella, s: Sezione, extra: List<String>): Pair<SQLiteStatement, List<Pair<Int, Colonna>>> {
        val dove = s.colonne.withIndex().associate { it.value to it.index }
        // Una colonna obbligatoria che il file non conosce prende il valore vuoto, altrimenti la riga verrebbe scartata in silenzio.
        val colonne = t.colonne.filter { it.nome in dove || it.obbligatoria }.map { (dove[it.nome] ?: -1) to it }
        val nomi = extra + colonne.map { it.second.nome }
        return db.compileStatement("INSERT OR IGNORE INTO ${t.nome} (${nomi.joinToString { "\"$it\"" }}) VALUES (${nomi.joinToString { "?" }})") to colonne
    }

    private fun lega(st: SQLiteStatement, da: Int, r: JSONArray, colonne: List<Pair<Int, Colonna>>, pronti: Map<String, String?>) {
        for ((k, c) in colonne.withIndex()) {
            val n = da + k
            when (val v = if (c.first < 0) null else r.opt(c.first)) {
                null, JSONObject.NULL -> if (!c.second.obbligatoria) st.bindNull(n) else when (c.second.tipo) { "TEXT" -> st.bindString(n, ""); "BLOB" -> st.bindBlob(n, ByteArray(0)); else -> st.bindLong(n, 0) }
                is Int -> st.bindLong(n, v.toLong())
                is Long -> st.bindLong(n, v)
                is Number -> st.bindDouble(n, v.toDouble())
                is JSONObject -> when {
                    v.has("b64") -> st.bindBlob(n, android.util.Base64.decode(v.getString("b64"), android.util.Base64.DEFAULT))
                    v.has("reale") -> st.bindDouble(n, v.getString("reale").toDouble())
                    v.has("allegato") -> pronti[v.getString("allegato")]?.let { st.bindString(n, it) } ?: st.bindNull(n)
                    else -> st.bindNull(n)
                }
                else -> st.bindString(n, v.toString())
            }
        }
    }

    private fun unisciSemplici(db: SQLiteDatabase, t: Tabella, s: Sezione, oro: Orologio, utente: Long, padri: LongArray?) {
        val conUtente = padri == null && haUtente(db, t.nome)
        val extra = if (padri != null) listOf(Tabelle.idDelPadre(t)) else listOfNotNull("DEVICE_ID", "USER_ID".takeIf { conUtente })
        val (st, colonne) = prepara(db, t, s, extra)
        st.use {
            for (r in s.righe) {
                if (padri != null) st.bindLong(1, padri.getOrNull(r.optInt(0, -1))?.takeIf { it >= 0 } ?: continue)
                else { st.bindLong(1, oro.id); if (conUtente) st.bindLong(2, utente) }
                lega(st, extra.size + 1, r, colonne, emptyMap())
                val entrata = st.executeInsert() >= 0
                if (entrata) aggiunte++
                if (padri == null) ricevuta(db, t, oro, r, colonne, entrata, emptyMap())
            }
        }
    }

    /** Righe del file che si sta leggendo: com'erano l'ultima volta e come sono adesso. */
    private class Ricevute(val prima: Map<String, Int>) { val adesso = HashMap<String, Int>() }
    private var ricevute: Ricevute? = null

    private fun ricevuta(db: SQLiteDatabase, t: Tabella, oro: Orologio, r: JSONArray, colonne: List<Pair<Int, Colonna>>, entrata: Boolean, pronti: Map<String, String?>, id: Long = -1) {
        val ric = ricevute ?: return
        val dati = colonne.filter { it.first >= 0 }
        val valori = t.ordine.filter { it != "DEVICE_ID" && it != t.numerata?.id }.map { k -> k to (dati.firstOrNull { it.second.nome == k }?.let { r.opt(it.first) } as? Number ?: return).toLong() }
        val chiave = t.nome + valori.joinToString("") { "|${it.second}" }
        val dove = if (id >= 0) "${t.numerata!!.id}=$id" else "DEVICE_ID=${oro.id}" + valori.joinToString("") { " AND \"${it.first}\"=${it.second}" }
        fun impronta() = db.rawQuery("SELECT ${dati.joinToString { "\"${it.second.nome}\"" }} FROM ${t.nome} WHERE $dove", null).use { c ->
            if (!c.moveToFirst()) 0 else (0 until c.columnCount).fold(17) { h, i -> h * 31 + when (c.getType(i)) { Cursor.FIELD_TYPE_NULL -> 0; Cursor.FIELD_TYPE_BLOB -> c.getBlob(i).contentHashCode(); else -> c.getString(i).hashCode() } }
        }
        if (!entrata) {
            val prima = ric.prima[chiave] ?: return
            if (impronta() != prima) return
            val cambia = dati.filter { d -> valori.none { it.first == d.second.nome } }
            if (cambia.isEmpty()) return
            db.compileStatement("UPDATE ${t.nome} SET ${cambia.joinToString { "\"${it.second.nome}\"=?" }} WHERE $dove").use { lega(it, 1, r, cambia, pronti); it.executeUpdateDelete() }
        }
        val ora = impronta()
        if (!entrata && ora != ric.prima[chiave]) corrette++
        ric.adesso[chiave] = ora
    }

    /** Per ogni riga del file, il numero che ha qui; -1 se non deve entrare. */
    private fun unisciNumerate(db: SQLiteDatabase, t: Tabella, s: Sezione, oro: Orologio, utente: Long, pronti: Map<String, String?>, nuove: MutableList<String>, manca: () -> Unit): LongArray {
        val n = t.numerata!!
        val dove = n.chiave.map(s.colonne::indexOf)
        if (dove.any { it < 0 }) return LongArray(s.righe.size) { -1 }
        val conUtente = haUtente(db, t.nome)
        val extra = listOfNotNull("DEVICE_ID", "USER_ID".takeIf { conUtente })
        val volte = HashMap<List<Long>, Int>()
        val (st, colonne) = prepara(db, t, s, extra)
        return st.use {
            LongArray(s.righe.size) { i ->
                val r = s.righe[i]
                val k = dove.map { r.optLong(it) }
                val volta = volte.merge(k, 1, Int::plus)!! - 1
                val qui = db.rawQuery("SELECT ${n.id} FROM ${t.nome} WHERE DEVICE_ID=${oro.id} AND ${n.chiave.indices.joinToString(" AND ") { "${n.chiave[it]}=${k[it]}" }} ORDER BY ${n.id} LIMIT 1 OFFSET $volta", null)
                    .use { c -> if (c.moveToFirst()) c.getLong(0) else -1L }
                if (qui >= 0) {
                    // Un allegato non ancora arrivato non deve togliere quello che c'è.
                    if (allegatiMancanti(r, pronti)) manca() else ricevuta(db, t, oro, r, colonne, false, pronti, qui)
                    return@LongArray qui
                }
                val chiave = chiaveRiga(t, oro.indirizzo, k, volta)
                if (stato.noto(chiave)) return@LongArray -1
                if (allegatiMancanti(r, pronti)) { manca(); return@LongArray -1 }
                st.bindLong(1, oro.id); if (conUtente) st.bindLong(2, utente)
                lega(st, extra.size + 1, r, colonne, pronti)
                st.executeInsert().also { if (it >= 0) { aggiunte++; nuove += chiave; ricevuta(db, t, oro, r, colonne, true, pronti, it) } }
            }
        }
    }

    private fun allegatiMancanti(r: JSONArray, pronti: Map<String, String?>) =
        (0 until r.length()).any { j -> (r.opt(j) as? JSONObject)?.optString("allegato")?.ifEmpty { null }?.let { pronti[it] == null } == true }

    private val utenti = HashMap<String, Boolean>()
    private fun haUtente(db: SQLiteDatabase, tabella: String) = utenti.getOrPut(tabella) {
        db.rawQuery("SELECT * FROM $tabella LIMIT 0", null).use { it.getColumnIndex("USER_ID") >= 0 }
    }

    // ---------- scrittura ----------

    private fun esporta(completo: Boolean, conflitti: List<String>) {
        val oggi = Formato.giornoDi(adesso(), true)
        val orologi = orologi()
        if (orologi.isNotEmpty()) scriviSeCambia("$mia/LEGGIMI.txt", LEGGIMI.toByteArray())
        for (o in orologi) {
            if (fermati()) return
            val base = "$mia/${Nomi.sicuro(o.indirizzo)}"
            pulisci(base)
            val unita = HashMap<String, Boolean>()
            val firme = banca.leggi { db -> firme(db, o, unita) }
            val vecchie = stato.firme(o.indirizzo)
            val forzati = conflitti.filter { it.startsWith("$base/") }.mapNotNull { Nomi.giorno(it.substringAfterLast('/'))?.let(Formato::numeroGiorno) }.toSet()
            val presenti = HashMap<Long, Voce>()
            for (a in cartella.elenco(base).filter { it.cartella && it.nome.length == 4 && it.nome.all(Char::isDigit) }) {
                pulisci("$base/${a.nome}")
                for (v in cartella.elenco("$base/${a.nome}")) if (!v.cartella && !Nomi.conflitto(v.nome)) Nomi.giorno(v.nome)?.let(Formato::numeroGiorno)?.let { presenti[it] = v }
            }
            scriviSeCambia("$base/$OROLOGIO", scheda(o))
            val allegatiUsati = HashSet<String>()
            val cambiati = HashSet<Long>()
            val anni = HashSet<String>()
            // Dal più recente: se ci si ferma a metà, i dati nuovi sono già usciti.
            for (g in (firme.keys + vecchie.keys + presenti.keys).sortedDescending()) {
                if (fermati()) return
                val percorso = percorso(base, g)
                val rotto = percorso in rotti
                val daFare = completo || rotto || percorso in daRifare || g in forzati || g > oggi - RIGUARDA || firme[g] != vecchie[g] || presenti[g] == null
                if (!daFare) continue
                val byte = banca.leggi { db -> componi(db, o, g, unita) { f -> allegaNome(f)?.also { allegatiUsati += it } } }
                if (byte == null) {
                    // Il giorno non ha più righe qui. Si toglie solo un file che era stato letto per intero.
                    if (presenti[g] != null && !rotto && stato.file(percorso) != null) { cartella.cancella(percorso); stato.togliFile(percorso); cambiati += g }
                    if (g in vecchie) stato.segnaGiorno(o.indirizzo, g, null)
                    continue
                }
                copiaAllegati(base)
                val impronta = sha256(byte)
                val noto = stato.file(percorso)
                val uguale = presenti[g]?.let { it.dimensione == byte.size.toLong() && noto != null && noto.impronta == impronta && noto.modificato == it.modificato } == true
                if (!uguale) {
                    cartella.scriviSicuro(percorso, impronta) { ByteArrayInputStream(byte) }
                    cartella.elenco(percorso.substringBeforeLast('/')).firstOrNull { it.nome == percorso.substringAfterLast('/') }?.let { stato.segnaFile(percorso, it, impronta); recenti += it.modificato to percorso }
                    scritti++; cambiati += g
                } else recenti += presenti.getValue(g).modificato to percorso
                stato.segnaGiorno(o.indirizzo, g, firme[g])
                anni += percorso.substringBeforeLast('/')
            }
            for (c in conflitti.filter { it.startsWith("$base/") }) { cartella.cancella(c); stato.togliFile(c) }
            if (completo) for (v in cartella.elenco("$base/$ALLEGATI")) if (!v.cartella && v.nome !in allegatiUsati) cartella.cancella("$base/$ALLEGATI/${v.nome}")
            riepiloghi(o, base, cambiati, firme.keys)
        }
    }

    private fun percorso(base: String, g: Long) = Formato.nomeGiorno(g).let { "$base/${it.take(4)}/$it.jsonl" }

    /** Temporanei rimasti da un'interruzione, e conflitti di file che si rifanno da soli. Solo nella propria cartella. */
    private fun pulisci(dove: String) {
        for (v in cartella.elenco(dove)) if (!v.cartella && (Nomi.nostroTemporaneo(v.nome) || (Nomi.conflitto(v.nome) && Nomi.giorno(v.nome) == null))) cartella.cancella("$dove/${v.nome}")
    }

    private fun scriviSeCambia(percorso: String, byte: ByteArray) {
        val ora = cartella.apri(percorso)?.use { it.readBytes() }
        if (ora == null || !ora.contentEquals(byte)) cartella.scriviSicuro(percorso, sha256(byte)) { ByteArrayInputStream(byte) }
    }

    private fun scheda(o: Orologio) = (JSONObject().put("formato", "${Formato.NOME}-orologio").put("id", o.indirizzo).put("nome", o.nome).put("produttore", o.produttore)
        .put("tipo", o.nomeTipo).apply { o.tipo?.let { put("numero_tipo", it) }; o.modello?.let { put("modello", it) }; o.alias?.let { put("alias", it) } }.toString(1) + "\n").toByteArray()

    /** Per ogni giorno, quante righe ci sono: dice quali giorni rifare senza rileggere tutto. */
    private fun firme(db: SQLiteDatabase, o: Orologio, unita: MutableMap<String, Boolean>): Map<Long, String> {
        val f = HashMap<Long, StringBuilder>()
        for (t in tabelle.values) {
            val ts = t.istante ?: continue
            val massimo = db.rawQuery("SELECT MAX($ts) FROM ${t.nome} WHERE DEVICE_ID=${o.id}", null).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null } ?: continue
            val ms = massimo >= MILLISECONDI
            unita[t.nome] = ms
            val passo = if (ms) 86_400_000L else 86_400L
            val limiti = "DEVICE_ID=${o.id} AND $ts>=0 AND $ts<${ULTIMO_GIORNO * passo}"
            if (t.numerata == null) db.rawQuery("SELECT $ts/$passo, COUNT(*) FROM ${t.nome} WHERE $limiti GROUP BY 1", null).use { c ->
                while (c.moveToNext()) f.getOrPut(c.getLong(0), ::StringBuilder).append(t.nome).append('=').append(c.getLong(1)).append(';')
            } else {
                // Poche righe, che si possono modificare a mano: conta anche il contenuto.
                val testo = t.colonne.filter { it.tipo != "BLOB" }.map { it.nome }
                val somme = HashMap<Long, Int>()
                db.rawQuery("SELECT $ts/$passo, ${testo.joinToString()} FROM ${t.nome} WHERE $limiti ORDER BY ${t.ordine.joinToString()}", null).use { c ->
                    while (c.moveToNext()) somme.merge(c.getLong(0), (1..testo.size).fold(7) { h, i -> h * 31 + (c.getString(i)?.hashCode() ?: 0) }) { a, b -> a * 31 + b }
                }
                for ((g, s) in somme) f.getOrPut(g, ::StringBuilder).append(t.nome).append('#').append(s).append(';')
            }
        }
        return f.mapValues { it.value.toString() }
    }

    private fun componi(db: SQLiteDatabase, o: Orologio, g: Long, unita: Map<String, Boolean>, allega: (String) -> String?): ByteArray? {
        val s = Formato.Scrittore(Formato.nomeGiorno(g), o.indirizzo)
        for (t in tabelle.values) {
            val ms = unita[t.nome] ?: continue
            val passo = if (ms) 86_400_000L else 86_400L
            val n = t.numerata
            val id = if (n != null) "${n.id}, " else ""
            val padri = ArrayList<Long>()
            db.rawQuery("SELECT $id${t.nomiColonne.joinToString { "\"$it\"" }} FROM ${t.nome} WHERE DEVICE_ID=${o.id} AND ${t.istante}>=${g * passo} AND ${t.istante}<${(g + 1) * passo} ORDER BY ${t.ordine.joinToString()}", null).use { c ->
                val da = if (n != null) 1 else 0
                val ts = da + t.nomiColonne.indexOf(t.istante)
                var prima = true
                while (c.moveToNext()) {
                    if (prima) { s.sezione(t); prima = false }
                    if (n != null) padri += c.getLong(0)
                    val sec = Math.floorMod(if (ms) Math.floorDiv(c.getLong(ts), 1000L) else c.getLong(ts), 86_400L)
                    s.inizio(String.format(Locale.ROOT, "%02d:%02d:%02d", sec / 3600, sec / 60 % 60, sec % 60))
                    riga(c, da, t, s, allega)
                }
            }
            for (nome in n?.dettagli.orEmpty()) {
                val d = tabelle[nome] ?: continue
                var prima = true
                for ((i, p) in padri.withIndex()) db.rawQuery("SELECT ${d.nomiColonne.joinToString { "\"$it\"" }} FROM $nome WHERE ${n!!.id}=$p ORDER BY ${d.ordine.joinToString()}", null).use { c ->
                    while (c.moveToNext()) { if (prima) { s.sezione(d); prima = false }; s.inizio(i); riga(c, 0, d, s, allega) }
                }
            }
        }
        return if (s.righe == 0) null else s.chiudi()
    }

    private fun riga(c: Cursor, da: Int, t: Tabella, s: Formato.Scrittore, allega: (String) -> String?) {
        for ((i, nome) in t.nomiColonne.withIndex()) when (c.getType(da + i)) {
            Cursor.FIELD_TYPE_NULL -> s.nullo()
            Cursor.FIELD_TYPE_INTEGER -> s.intero(c.getLong(da + i))
            Cursor.FIELD_TYPE_FLOAT -> s.reale(c.getDouble(da + i))
            Cursor.FIELD_TYPE_BLOB -> s.byte(c.getBlob(da + i))
            else -> if (nome in Tabelle.PERCORSI) allega(c.getString(da + i))?.let(s::allegato) ?: s.nullo() else s.testo(c.getString(da + i))
        }
        s.chiudiRiga()
    }

    private val daCopiare = LinkedHashMap<String, File>()

    /** Il nome dell'allegato comincia con la sua impronta, così chi lo legge sa se è intero. */
    private fun allegaNome(percorso: String): String? {
        val f = File(percorso)
        if (!f.isFile || f.length() == 0L) return null
        val h = FileInputStream(f).use(::sha256).take(IMPRONTA)
        // Un allegato ricevuto da un altro telefono ha già il suo nome.
        val nome = if (f.name.startsWith("$h-")) f.name else "$h-${Nomi.sicuro(f.name)}"
        daCopiare[nome] = f
        return nome
    }

    private fun copiaAllegati(base: String) {
        if (daCopiare.isEmpty()) return
        val qui = cartella.elenco("$base/$ALLEGATI").associateBy { it.nome }
        for ((nome, f) in daCopiare) if (qui[nome]?.dimensione != f.length()) cartella.scriviSicuro("$base/$ALLEGATI/$nome", FileInputStream(f).use(::sha256)) { FileInputStream(f) }
        daCopiare.clear()
    }

    /** Un giorno del telefono può toccare due giorni UTC: si rifanno anche i vicini. */
    private fun riepiloghi(o: Orologio, base: String, cambiati: Set<Long>, conDati: Set<Long>) {
        val fai = riepilogo ?: return
        val esistenti = cartella.elenco(base).filter { !it.cartella && it.nome.startsWith("riepilogo-") && it.nome.endsWith(".csv") }.map { it.nome }
        if (cambiati.isEmpty() && (esistenti.isNotEmpty() || conDati.isEmpty())) return
        val giorni = (if (esistenti.isEmpty()) conDati else cambiati).flatMap { listOf(it - 1, it, it + 1) }.toSet()
        val prima = esistenti.associateWith { n -> cartella.apri("$base/$n")?.use { String(it.readBytes()) }.orEmpty() }
        for ((nome, testo) in fai(o, giorni, prima)) scriviSeCambia("$base/$nome", testo.toByteArray())
    }

    companion object {
        const val DATI = "dati"
        const val ALLEGATI = "allegati"
        const val OROLOGIO = "orologio.json"
        private const val IMPRONTA = 32
        /** I giorni recenti si ricontrollano sempre: l'orologio può correggere valori già mandati. */
        private const val RIGUARDA = 14
        private const val MILLISECONDI = 100_000_000_000L
        private const val ULTIMO_GIORNO = 47_482L // 2100-01-01

        const val LEGGIMI = """ORTIX SMARTWATCH: I DATI DEL TUO OROLOGIO

Ogni telefono scrive solo nella propria cartella. Chi apre questi file legge i tuoi dati di salute.

riepilogo-ANNO.csv   una riga al giorno: passi, battito, ossigeno, sonno. Si apre con un foglio di calcolo.
ANNO/GIORNO.jsonl    tutte le misure di un giorno UTC, in testo. Una riga per misura; la riga con
                     "colonne" dice che cosa significano i valori. L'ultima riga permette di capire
                     se il file è intero: se lo modifichi, l'app non lo rilegge più.
allegati/            tracce e file degli allenamenti. Possono contenere i luoghi in cui sei stato.
orologio.json        nome e modello dell'orologio.

Non ci sono chiavi, password, contatti o messaggi. Quelli stanno solo nella copia completa cifrata,
nella cartella "copie".
"""
    }
}
