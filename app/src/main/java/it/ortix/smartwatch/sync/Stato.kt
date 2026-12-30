/*  Copyright (C) 2026 Alan Bimbati

    This file is part of Ortix Smartwatch, a modified version of Gadgetbridge.

    Ortix Smartwatch is free software: you can redistribute it and/or modify
    it under the terms of the GNU Affero General Public License as published
    by the Free Software Foundation, either version 3 of the License, or
    (at your option) any later version. It comes WITHOUT ANY WARRANTY.
    See <https://www.gnu.org/licenses/>. */
package it.ortix.smartwatch.sync

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.io.Closeable

/**
 * Che cosa è già stato letto e scritto. Sta nella memoria privata dell'app, mai nella cartella né nei
 * salvataggi. Si può perdere: il giro dopo rilegge tutto, e rileggere non crea doppioni.
 *
 * [Closeable] è dichiarato apposta: SQLiteOpenHelper è AutoCloseable solo da Android 10, e su Android 7-9
 * «use» faceva cadere l'app alla chiusura (scelta della cartella e ogni giro di sincronizzazione).
 */
class Stato(context: Context, nome: String = NOME) : SQLiteOpenHelper(context, nome, null, 1), Closeable {
    class Noto(val dimensione: Long, val modificato: Long, val impronta: String?)

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE file (percorso TEXT PRIMARY KEY, dimensione INTEGER NOT NULL, modificato INTEGER NOT NULL, impronta TEXT) WITHOUT ROWID")
        db.execSQL("CREATE TABLE giorni (orologio TEXT NOT NULL, giorno INTEGER NOT NULL, firma TEXT NOT NULL, PRIMARY KEY (orologio, giorno)) WITHOUT ROWID")
        db.execSQL("CREATE TABLE noti (chiave TEXT PRIMARY KEY) WITHOUT ROWID")
        db.execSQL("CREATE TABLE ricevute (percorso TEXT NOT NULL, riga TEXT NOT NULL, giorno INTEGER NOT NULL, impronta INTEGER NOT NULL, PRIMARY KEY (percorso, riga)) WITHOUT ROWID")
    }

    override fun onUpgrade(db: SQLiteDatabase, prima: Int, dopo: Int) = Unit

    fun file(percorso: String): Noto? = readableDatabase.rawQuery("SELECT dimensione, modificato, impronta FROM file WHERE percorso=?", arrayOf(percorso)).use {
        if (it.moveToFirst()) Noto(it.getLong(0), it.getLong(1), it.getString(2)) else null
    }

    fun segnaFile(percorso: String, v: Voce, impronta: String?) {
        writableDatabase.replace("file", null, ContentValues().apply { put("percorso", percorso); put("dimensione", v.dimensione); put("modificato", v.modificato); put("impronta", impronta) })
    }

    fun togliFile(percorso: String) { writableDatabase.delete("file", "percorso=?", arrayOf(percorso)) }

    fun firme(orologio: String): Map<Long, String> = readableDatabase.rawQuery("SELECT giorno, firma FROM giorni WHERE orologio=?", arrayOf(orologio)).use {
        buildMap { while (it.moveToNext()) put(it.getLong(0), it.getString(1)) }
    }

    fun segnaGiorno(orologio: String, giorno: Long, firma: String?) {
        if (firma == null) writableDatabase.delete("giorni", "orologio=? AND giorno=?", arrayOf(orologio, "$giorno"))
        else writableDatabase.replace("giorni", null, ContentValues().apply { put("orologio", orologio); put("giorno", giorno); put("firma", firma) })
    }

    fun noto(chiave: String) = readableDatabase.rawQuery("SELECT 1 FROM noti WHERE chiave=?", arrayOf(chiave)).use { it.moveToFirst() }

    fun segnaNoti(chiavi: Collection<String>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.compileStatement("INSERT OR IGNORE INTO noti VALUES (?)").use { s -> for (k in chiavi) { s.bindString(1, k); s.executeInsert() } }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    /** Le righe recenti prese da questo file, e com'erano: solo chi le ha mandate può correggerle, e solo se qui non sono cambiate. */
    fun ricevute(percorso: String): Map<String, Int> = readableDatabase.rawQuery("SELECT riga, impronta FROM ricevute WHERE percorso=?", arrayOf(percorso)).use {
        buildMap { while (it.moveToNext()) put(it.getString(0), it.getInt(1)) }
    }

    fun segnaRicevute(percorso: String, giorno: Long, righe: Map<String, Int>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.compileStatement("INSERT OR REPLACE INTO ricevute VALUES (?,?,?,?)").use { s ->
                for ((r, i) in righe) { s.bindString(1, percorso); s.bindString(2, r); s.bindLong(3, giorno); s.bindLong(4, i.toLong()); s.executeInsert() }
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    fun togliRicevute(primaDi: Long) { writableDatabase.delete("ricevute", "giorno<?", arrayOf("$primaDi")) }

    fun orologiNoti(): List<String> = readableDatabase.rawQuery("SELECT chiave FROM noti WHERE chiave LIKE '$OROLOGIO%'", null).use {
        buildList { while (it.moveToNext()) add(it.getString(0).removePrefix(OROLOGIO)) }
    }

    /** Dell'orologio tolto resta solo il fatto che è stato tolto. */
    fun dimentica(orologio: String, cartella: String) {
        writableDatabase.execSQL("DELETE FROM file WHERE instr(percorso, ?) > 0", arrayOf(cartella))
        writableDatabase.execSQL("DELETE FROM ricevute WHERE instr(percorso, ?) > 0", arrayOf(cartella))
        writableDatabase.execSQL("DELETE FROM giorni WHERE orologio = ?", arrayOf(orologio))
        writableDatabase.execSQL("DELETE FROM noti WHERE instr(chiave, ?) > 0 AND chiave NOT LIKE '$OROLOGIO%'", arrayOf("|$orologio|"))
    }

    /** Cartella nuova: file da rileggere, ma ciò che è stato cancellato qui resta cancellato. */
    fun cambiaCartella() { writableDatabase.delete("file", null, null); writableDatabase.delete("giorni", null, null); writableDatabase.delete("ricevute", null, null) }

    /** Database dell'app sostituito o svuotato: niente di ciò che si sapeva vale ancora. */
    fun azzera() { cambiaCartella(); writableDatabase.delete("noti", null, null) }

    companion object { 
        const val NOME = "ortix_sync.db"
        const val OROLOGIO = "orologio|"
    }
}
