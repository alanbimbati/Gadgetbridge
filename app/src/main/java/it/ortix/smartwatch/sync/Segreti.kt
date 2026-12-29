/*  Copyright (C) 2026 Alan Bimbati

    This file is part of Ortix Smartwatch, a modified version of Gadgetbridge.

    Ortix Smartwatch is free software: you can redistribute it and/or modify
    it under the terms of the GNU Affero General Public License as published
    by the Free Software Foundation, either version 3 of the License, or
    (at your option) any later version. It comes WITHOUT ANY WARRANTY.
    See <https://www.gnu.org/licenses/>. */
package it.ortix.smartwatch.sync

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * I segreti di questo telefono: chiave di Syncthing e chiave delle copie. Sono cifrati con una chiave AES del Keystore
 * di Android, in preferenze che i salvataggi di Gadgetbridge non includono. Il backup di Android è spento nel manifest.
 */
class Segreti(context: Context, private val chiave: () -> SecretKey = ::chiaveKeystore) {
    private val prefs = context.getSharedPreferences("ortix_segreti", Context.MODE_PRIVATE)

    fun ha(nome: String) = prefs.contains(nome)

    /** Null se non c'è, o se il Keystore non sa più decifrarlo. */
    fun leggi(nome: String): ByteArray? = runCatching {
        val b = Base64.decode(prefs.getString(nome, null) ?: return null, Base64.NO_WRAP)
        Cipher.getInstance(MODO).apply { init(Cipher.DECRYPT_MODE, chiave(), GCMParameterSpec(128, b, 0, 12)); updateAAD(nome.toByteArray()) }.doFinal(b, 12, b.size - 12)
    }.getOrNull()

    fun salva(nome: String, valore: ByteArray) {
        val c = Cipher.getInstance(MODO).apply { init(Cipher.ENCRYPT_MODE, chiave()); updateAAD(nome.toByteArray()) }
        prefs.edit { putString(nome, Base64.encodeToString(c.iv + c.doFinal(valore), Base64.NO_WRAP)) }
    }

    fun togli(nome: String) = prefs.edit { remove(nome) }

    fun syncthing(): StLink? = leggi(SYNCTHING)?.let { StLink(prefs.getBoolean("st_https", true), prefs.getInt("st_porta", StClient.PORT), prefs.getString("st_certificato", null), String(it)) }

    fun salvaSyncthing(l: StLink) {
        prefs.edit { putBoolean("st_https", l.https); putInt("st_porta", l.port); putString("st_certificato", l.certificate) }
        salva(SYNCTHING, l.key.toByteArray())
    }

    companion object {
        const val SYNCTHING = "syncthing"
        const val COPIA = "copia"
        private const val MODO = "AES/GCM/NoPadding"
    }
}

private fun chiaveKeystore(): SecretKey {
    val alias = "ortix_smartwatch"
    val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    (store.getKey(alias, null) as? SecretKey)?.let { return it }
    return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
        init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
    }.generateKey()
}
