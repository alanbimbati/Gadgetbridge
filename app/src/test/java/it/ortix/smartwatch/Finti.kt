/*  Copyright (C) 2026 Alan Bimbati

    This file is part of Ortix Smartwatch, a modified version of Gadgetbridge.

    Ortix Smartwatch is free software: you can redistribute it and/or modify
    it under the terms of the GNU Affero General Public License as published
    by the Free Software Foundation, either version 3 of the License, or
    (at your option) any later version. It comes WITHOUT ANY WARRANTY.
    See <https://www.gnu.org/licenses/>. */
package it.ortix.smartwatch

import android.database.sqlite.SQLiteDatabase
import it.ortix.smartwatch.sync.BancaDati
import it.ortix.smartwatch.sync.Cartella
import it.ortix.smartwatch.sync.Esito
import it.ortix.smartwatch.sync.Motore
import it.ortix.smartwatch.sync.Stato
import it.ortix.smartwatch.sync.Voce
import nodomain.freeyourgadget.gadgetbridge.entities.DaoMaster
import org.robolectric.RuntimeEnvironment
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.time.Instant

const val POLSO = "AA:BB:CC:00:00:01"
fun ms(t: String) = Instant.parse(t).toEpochMilli()

/** Una cartella che si comporta come quelle di Android: rinominare sopra un file esistente dà un altro nome. */
class CartellaFinta(val radice: File) : Cartella {
    /** Chiamata prima di ogni modifica: può lanciare, come se l'app si fermasse lì. */
    var prima: (String, String) -> Unit = { _, _ -> }
    val modifiche = ArrayList<String>()
    private fun f(p: String) = if (p.isEmpty()) radice else File(radice, p)
    override fun elenco(percorso: String) = f(percorso).listFiles().orEmpty().map { Voce(it.name, it.isDirectory, it.length(), it.lastModified()) }
    override fun apri(percorso: String): InputStream? = f(percorso).takeIf { it.isFile }?.inputStream()
    override fun crea(percorso: String, scrivi: (OutputStream) -> Unit) { prima("crea", percorso); modifiche += percorso; f(percorso).run { parentFile!!.mkdirs(); outputStream().use(scrivi) }; prima("creato", percorso) }
    override fun rinomina(percorso: String, nome: String): String {
        prima("rinomina", percorso)
        val a = File(f(percorso).parentFile, nome).let { if (it.exists()) File(it.parentFile, "$nome (1)") else it }
        if (!f(percorso).renameTo(a)) throw IOException("rinomina"); return a.name
    }
    override fun cancella(percorso: String) { prima("cancella", percorso); if (!f(percorso).deleteRecursively()) throw IOException("cancella") }
}

/** Un telefono finto: database con lo schema vero di Gadgetbridge, memoria privata e la propria copia della cartella. */
class TelefonoFinto(val nome: String, base: File, val cartella: CartellaFinta) : BancaDati {
    val privata = File(base, nome).apply { mkdirs() }
    val db: SQLiteDatabase = SQLiteDatabase.openOrCreateDatabase(File(privata, "gb.db"), null).also { DaoMaster.createAllTables(it, true) }
    val stato = Stato(RuntimeEnvironment.getApplication(), "stato-$nome-${System.nanoTime()}.db")
    var adesso = ms("2026-03-10T12:00:00Z")
    init { metti("USER", "_id" to 1, "NAME" to "Prova") }

    override fun <T> leggi(f: (SQLiteDatabase) -> T) = f(db)
    override fun <T> scrivi(f: (SQLiteDatabase) -> T) = f(db)
    override fun utente() = 1L

    /** Inserisce o sostituisce, come fa Gadgetbridge. Le colonne obbligatorie non indicate valgono zero o vuoto. */
    fun metti(tabella: String, vararg v: Pair<String, Any?>): Long {
        val dati = v.toMap().toMutableMap()
        db.rawQuery("PRAGMA table_info($tabella)", null).use { c -> while (c.moveToNext()) if (c.getInt(3) != 0 && c.getInt(5) == 0) dati.putIfAbsent(c.getString(1), if (c.getString(2) == "TEXT") "" else 0) }
        db.execSQL("INSERT OR REPLACE INTO $tabella (${dati.keys.joinToString()}) VALUES (${dati.keys.joinToString { "?" }})", dati.values.toTypedArray())
        return numero("SELECT last_insert_rowid()")
    }

    fun orologio(indirizzo: String = POLSO, tipo: String = "AK102"): Long = metti("DEVICE", "NAME" to "Orologio di prova", "MANUFACTURER" to "Prova", "IDENTIFIER" to indirizzo, "TYPE" to 1, "TYPE_NAME" to tipo, "ALIAS" to "Polso")
    fun misura(dev: Long, quando: String, passi: Int, battito: Int = 70) = metti("AK102_ACTIVITY_SAMPLE", "TIMESTAMP" to ms(quando) / 1000, "DEVICE_ID" to dev, "USER_ID" to 1, "STEPS" to passi, "HEART_RATE" to battito)
    fun ossigeno(dev: Long, quando: String, v: Int) = metti("GENERIC_SPO2_SAMPLE", "TIMESTAMP" to ms(quando), "DEVICE_ID" to dev, "USER_ID" to 1, "SPO2" to v)
    fun allenamento(dev: Long, quando: String, nome: String, traccia: String? = null) =
        metti("BASE_ACTIVITY_SUMMARY", "NAME" to nome, "START_TIME" to ms(quando), "END_TIME" to ms(quando) + 1_800_000, "ACTIVITY_KIND" to 16, "DEVICE_ID" to dev, "USER_ID" to 1, "GPX_TRACK" to traccia)

    fun numero(sql: String) = db.rawQuery(sql, null).use { it.moveToFirst(); it.getLong(0) }
    fun testo(sql: String): String? = db.rawQuery(sql, null).use { if (it.moveToFirst()) it.getString(0) else null }
    fun conta(tabella: String) = numero("SELECT COUNT(*) FROM $tabella")
    val id get() = numero("SELECT _id FROM DEVICE")

    fun giro(completo: Boolean = false, tutto: Boolean = false, fermati: () -> Boolean = { false }): Esito = Motore(this, cartella, stato, nome, File(privata, "allegati"), { adesso }, fermati).esegui(completo, tutto)
    fun file(giorno: String, tel: String = nome) = File(cartella.radice, "dati/$tel/AA-BB-CC-00-00-01/${giorno.take(4)}/$giorno.jsonl")
}
