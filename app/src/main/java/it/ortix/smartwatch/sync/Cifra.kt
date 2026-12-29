/*  Copyright (C) 2026 Alan Bimbati

    This file is part of Ortix Smartwatch, a modified version of Gadgetbridge.

    Ortix Smartwatch is free software: you can redistribute it and/or modify
    it under the terms of the GNU Affero General Public License as published
    by the Free Software Foundation, either version 3 of the License, or
    (at your option) any later version. It comes WITHOUT ANY WARRANTY.
    See <https://www.gnu.org/licenses/>. */
package it.ortix.smartwatch.sync

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class PasswordSbagliata : IOException("La password non è giusta, oppure il file è danneggiato all'inizio.")

/**
 * Cifratura della copia completa. Testata: «ORTIXC1\n», giri (int), sale della password (16), sale del file (32).
 * Poi pezzi da 1 MiB in AES-256-GCM: il nonce è il numero del pezzo più il segno dell'ultimo, la testata è autenticata
 * con ogni pezzo. Un file accorciato, allungato o riordinato non si apre. Si legge anche con tools/ortix/apri_copia.py.
 */
object Cifra {
    private val MAGIA = "ORTIXC1\n".toByteArray()
    private const val PEZZO = 1 shl 20
    const val GIRI = 600_000
    private const val TAG = 16

    /** Ciò che resta sul telefono al posto della password. */
    class Chiave(val giri: Int, val sale: ByteArray, val k: ByteArray) {
        fun byte(): ByteArray = ByteBuffer.allocate(4 + 16 + 32).putInt(giri).put(sale).put(k).array()
        companion object {
            fun da(b: ByteArray): Chiave { val x = ByteBuffer.wrap(b); val g = x.int; return Chiave(g, ByteArray(16).also(x::get), ByteArray(32).also(x::get)) }
        }
    }

    fun chiave(password: String, sale: ByteArray = ByteArray(16).also { SecureRandom().nextBytes(it) }, giri: Int = GIRI) = Chiave(giri, sale, pbkdf2(password.toByteArray(), sale, giri))

    /** PBKDF2-HMAC-SHA256, un blocco. Android 7 non ha quello di sistema. */
    private fun pbkdf2(password: ByteArray, sale: ByteArray, giri: Int): ByteArray {
        val m = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(password, "HmacSHA256")) }
        m.update(sale); m.update(byteArrayOf(0, 0, 0, 1))
        val u = m.doFinal(); val t = u.copyOf()
        for (i in 1 until giri) { m.update(u); m.doFinal(u, 0); for (j in t.indices) t[j] = (t[j].toInt() xor u[j].toInt()).toByte() }
        return t
    }

    private fun perFile(k: ByteArray, sale: ByteArray) = SecretKeySpec(Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(k, "HmacSHA256")); update("ortix-copia".toByteArray()); doFinal(sale) }, "AES")
    private fun nonce(n: Long, ultimo: Boolean) = GCMParameterSpec(TAG * 8, ByteBuffer.allocate(12).putLong(n).putInt(if (ultimo) 1 else 0).array())

    private fun InputStream.riempi(b: ByteArray): Int { var n = 0; while (n < b.size) { val l = read(b, n, b.size - n); if (l < 0) break; n += l }; return n }

    fun chiudi(chiave: Chiave, da: InputStream, a: OutputStream) {
        val saleFile = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val testa = ByteBuffer.allocate(MAGIA.size + 4 + 16 + 32).put(MAGIA).putInt(chiave.giri).put(chiave.sale).put(saleFile).array()
        val k = perFile(chiave.k, saleFile)
        val o = DataOutputStream(a); o.write(testa)
        var ora = ByteArray(PEZZO); var dopo = ByteArray(PEZZO)
        var n = da.riempi(ora); var i = 0L
        while (true) {
            val m = if (n < PEZZO) 0 else da.riempi(dopo)
            val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, k, nonce(i++, m == 0)); updateAAD(testa) }
            o.write(c.doFinal(ora, 0, n))
            if (m == 0) break
            val x = ora; ora = dopo; dopo = x; n = m
        }
        o.flush()
    }

    /** [nota]: la chiave tenuta sul telefono, se il file è stato fatto con quella; evita di rifare i giri. */
    fun apri(password: String?, da: InputStream, a: OutputStream, nota: Chiave? = null) {
        val testa = ByteArray(MAGIA.size + 4 + 16 + 32)
        DataInputStream(da).readFully(testa)
        val b = ByteBuffer.wrap(testa)
        if (!ByteArray(MAGIA.size).also(b::get).contentEquals(MAGIA)) throw IOException("Non è una copia di Ortix Smartwatch.")
        val giri = b.int; val sale = ByteArray(16).also(b::get); val saleFile = ByteArray(32).also(b::get)
        if (giri !in 1..10_000_000) throw IOException("Copia danneggiata.")
        val chiave = nota?.takeIf { it.giri == giri && it.sale.contentEquals(sale) } ?: chiave(password ?: throw PasswordSbagliata(), sale, giri)
        val k = perFile(chiave.k, saleFile)
        var ora = ByteArray(PEZZO + TAG); var dopo = ByteArray(PEZZO + TAG)
        var n = da.riempi(ora); var i = 0L
        while (true) {
            val m = if (n < ora.size) 0 else da.riempi(dopo)
            if (n < TAG) throw IOException("Copia incompleta.")
            val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, k, nonce(i, m == 0)); updateAAD(testa) }
            val chiaro = try { c.doFinal(ora, 0, n) } catch (_: AEADBadTagException) { if (i == 0L) throw PasswordSbagliata() else throw IOException("Copia incompleta o danneggiata.") }
            a.write(chiaro); i++
            if (m == 0) break
            val x = ora; ora = dopo; dopo = x; n = m
        }
        a.flush()
    }
}
