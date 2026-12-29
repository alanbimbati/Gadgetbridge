/*  Copyright (C) 2026 Alan Bimbati

    This file is part of Ortix Smartwatch, a modified version of Gadgetbridge.

    Ortix Smartwatch is free software: you can redistribute it and/or modify
    it under the terms of the GNU Affero General Public License as published
    by the Free Software Foundation, either version 3 of the License, or
    (at your option) any later version. It comes WITHOUT ANY WARRANTY.
    See <https://www.gnu.org/licenses/>. */
package it.ortix.smartwatch.sync

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

class Voce(val nome: String, val cartella: Boolean, val dimensione: Long, val modificato: Long)

/** La cartella non c'è più, o il permesso è stato tolto. Non è un errore dei dati. */
class CartellaPersa(messaggio: String, causa: Throwable? = null) : IOException(messaggio, causa)

/** La cartella sincronizzata. I percorsi sono relativi, con «/». */
interface Cartella {
    /** Vuoto se il percorso non esiste. */
    fun elenco(percorso: String): List<Voce>
    fun apri(percorso: String): InputStream?
    /** Crea un file nuovo e le cartelle che mancano, e aspetta che sia sul disco. */
    fun crea(percorso: String, scrivi: (OutputStream) -> Unit)
    /** Come fa Android: se [nome] esiste già, non lo sovrascrive e può dare un altro nome. Restituisce quello vero. */
    fun rinomina(percorso: String, nome: String): String
    fun cancella(percorso: String)
}

object Nomi {
    private const val PRIMA = ".syncthing.ortix-"
    private val GIORNO = Regex("""(\d{4}-\d\d-\d\d)(\.sync-conflict-[0-9A-Za-z-]+)?\.jsonl""")

    fun temporaneo(nome: String) = "$PRIMA$nome.tmp"
    fun nostroTemporaneo(nome: String) = nome.startsWith(PRIMA) && nome.endsWith(".tmp")
    fun conflitto(nome: String) = nome.contains(".sync-conflict-")
    /** Il giorno del file, o null se non è un file di dati. Vale anche per le copie in conflitto. */
    fun giorno(nome: String): String? = GIORNO.matchEntire(nome)?.groupValues?.get(1)

    /** Un nome adatto a ogni disco. Se si perde qualcosa, un'impronta evita che due nomi diventino uguali. */
    fun sicuro(testo: String): String {
        val t = testo.replace(':', '-').replace(Regex("[^A-Za-z0-9._-]"), "_").trimStart('.').take(60)
        return if (t.isNotEmpty() && t == testo.replace(':', '-')) t else "${t.ifEmpty { "x" }}-${sha256(testo.toByteArray()).take(8)}"
    }
}

fun ByteArray.esadecimale() = joinToString("") { "%02x".format(it) }
fun sha256(b: ByteArray, fino: Int = b.size) = MessageDigest.getInstance("SHA-256").apply { update(b, 0, fino) }.digest().esadecimale()
fun sha256(i: InputStream): String {
    val d = MessageDigest.getInstance("SHA-256"); val b = ByteArray(65536)
    while (true) { val n = i.read(b); if (n < 0) return d.digest().esadecimale(); d.update(b, 0, n) }
}

/**
 * Scrive senza lasciare mai un file a metà con il nome buono: temporaneo (che Syncthing non invia),
 * rilettura, poi rinomina. Android non sa rinominare sopra un file esistente, quindi il vecchio si
 * toglie un attimo prima; se ci si ferma lì, il giro dopo il file manca e viene riscritto.
 */
fun Cartella.scriviSicuro(percorso: String, impronta: String, sorgente: () -> InputStream) {
    val dove = percorso.substringBeforeLast('/', ""); val nome = percorso.substringAfterLast('/')
    val temp = (if (dove.isEmpty()) "" else "$dove/") + Nomi.temporaneo(nome)
    val prima = elenco(dove)
    if (prima.any { it.nome == Nomi.temporaneo(nome) }) cancella(temp)
    try {
        crea(temp) { o -> sorgente().use { it.copyTo(o, 65536) } }
        if (apri(temp)?.use(::sha256) != impronta) throw IOException("Il file riletto è diverso da quello scritto: $nome")
        if (prima.any { it.nome == nome }) cancella(percorso)
        val vero = rinomina(temp, nome)
        if (vero != nome) {
            runCatching { cancella((if (dove.isEmpty()) "" else "$dove/") + vero) }
            throw IOException("Il file $nome è comparso durante la scrittura: si riprova al prossimo giro")
        }
    } catch (e: Exception) {
        if (e !is CartellaPersa) runCatching { if (elenco(dove).any { it.nome == Nomi.temporaneo(nome) }) cancella(temp) }
        throw e
    }
}
