/*  Copyright (C) 2026 Alan Bimbati

    This file is part of Ortix Smartwatch, a modified version of Gadgetbridge.

    Ortix Smartwatch is free software: you can redistribute it and/or modify
    it under the terms of the GNU Affero General Public License as published
    by the Free Software Foundation, either version 3 of the License, or
    (at your option) any later version. It comes WITHOUT ANY WARRANTY.
    See <https://www.gnu.org/licenses/>. */
package it.ortix.smartwatch.sync

import android.util.Base64
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.time.LocalDate

/** Un file del giorno già controllato: intero e con l'impronta giusta. */
class FileGiorno(val giorno: String, val orologio: String, val sezioni: List<Sezione>)
class Sezione(val tabella: String, val padre: String?, val colonne: List<String>, val righe: List<JSONArray>)

class FileRotto(messaggio: String) : Exception(messaggio)

/** Il formato descritto in docs/ortix/progetto.md: una riga JSON per misura, l'ultima riga chiude il file. */
object Formato {
    const val NOME = "ortix-smartwatch"
    const val VERSIONE = 1
    const val RIGA_PADRE = "riga_padre"
    const val ORA = "ora"
    const val MASSIMO = 96 shl 20

    fun giornoDi(istante: Long, millisecondi: Boolean) = Math.floorDiv(istante, if (millisecondi) 86_400_000L else 86_400L)
    fun nomeGiorno(giorno: Long): String = LocalDate.ofEpochDay(giorno).toString()
    fun numeroGiorno(nome: String): Long? = runCatching { LocalDate.parse(nome).toEpochDay() }.getOrNull()

    class Scrittore(giorno: String, orologio: String) {
        private val out = ByteArrayOutputStream(1 shl 16)
        private val riga = StringBuilder(256)
        var righe = 0; private set

        init {
            fine(JSONObject().put("formato", NOME).put("versione", VERSIONE).put("giorno", giorno).put("fuso", "UTC").put("orologio", orologio).toString())
        }

        private fun fine(testo: CharSequence) { out.write(testo.toString().toByteArray()); out.write('\n'.code) }

        fun sezione(t: Tabella) {
            val prima = if (t.padre != null) RIGA_PADRE else ORA
            val o = StringBuilder("{\"tabella\":").append(JSONObject.quote(t.nome)).append(",\"contenuto\":").append(JSONObject.quote(t.gruppo))
            if (t.padre != null) o.append(",\"padre\":").append(JSONObject.quote(t.padre))
            fine(o.append(",\"colonne\":").append(JSONArray(listOf(prima) + t.nomiColonne)).append('}'))
        }

        fun inizio(primo: Any) { riga.setLength(0); riga.append('['); if (primo is String) riga.append('"').append(primo).append('"') else riga.append(primo) }
        fun nullo() { riga.append(",null") }
        fun intero(v: Long) { riga.append(',').append(v) }
        fun reale(v: Double) { riga.append(','); if (v.isNaN() || v.isInfinite()) riga.append("{\"reale\":\"").append(v).append("\"}") else riga.append(v) }
        fun testo(v: String) { riga.append(',').append(JSONObject.quote(v)) }
        fun byte(v: ByteArray) { riga.append(",{\"b64\":\"").append(Base64.encodeToString(v, Base64.NO_WRAP)).append("\"}") }
        fun allegato(nome: String) { riga.append(",{\"allegato\":").append(JSONObject.quote(nome)).append('}') }
        fun chiudiRiga() { riga.append(']'); fine(riga); righe++ }

        fun chiudi(): ByteArray {
            val corpo = out.toByteArray()
            fine("{\"fine\":true,\"righe\":$righe,\"sha256\":\"${sha256(corpo)}\"}")
            return out.toByteArray()
        }
    }

    /** Controlla tutto prima di restituire qualcosa: un file a metà non arriva mai al database. */
    fun leggi(b: ByteArray): FileGiorno {
        if (b.isEmpty() || b.last() != '\n'.code.toByte()) throw FileRotto("incompleto")
        var i = b.size - 2
        while (i >= 0 && b[i] != '\n'.code.toByte()) i--
        if (i < 0) throw FileRotto("incompleto")
        try {
            val fine = JSONObject(String(b, i + 1, b.size - i - 2))
            if (!fine.optBoolean("fine")) throw FileRotto("incompleto")
            if (fine.optString("sha256") != sha256(b, i + 1)) throw FileRotto("modificato o danneggiato")
            val linee = String(b, 0, i).split('\n')
            val testa = JSONObject(linee[0])
            if (testa.optString("formato") != NOME) throw FileRotto("non è un file di Ortix Smartwatch")
            if (testa.optInt("versione") != VERSIONE) throw FileRotto("scritto da una versione più nuova dell'app")
            val sezioni = ArrayList<Sezione>(); var righe = ArrayList<JSONArray>(); var totale = 0
            for (l in linee.drop(1)) if (l.startsWith("{")) {
                val o = JSONObject(l); val c = o.getJSONArray("colonne")
                righe = ArrayList()
                sezioni += Sezione(o.getString("tabella"), o.optString("padre").ifEmpty { null }, List(c.length()) { c.getString(it) }, righe)
            } else {
                if (sezioni.isEmpty()) throw FileRotto("riga senza tabella")
                val r = JSONArray(l)
                if (r.length() != sezioni.last().colonne.size) throw FileRotto("riga con colonne diverse")
                righe += r; totale++
            }
            if (totale != fine.getInt("righe")) throw FileRotto("incompleto")
            return FileGiorno(testa.getString("giorno"), testa.getString("orologio"), sezioni)
        } catch (e: JSONException) {
            throw FileRotto("illeggibile")
        }
    }
}
