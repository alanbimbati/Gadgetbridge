/*  Copyright (C) 2026 Alan Bimbati

    This file is part of Ortix Smartwatch, a modified version of Gadgetbridge.

    Ortix Smartwatch is free software: you can redistribute it and/or modify
    it under the terms of the GNU Affero General Public License as published
    by the Free Software Foundation, either version 3 of the License, or
    (at your option) any later version. It comes WITHOUT ANY WARRANTY.
    See <https://www.gnu.org/licenses/>. */
package it.ortix.smartwatch.sync

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** La cartella scelta con il selettore di Android. */
class CartellaSaf(context: Context, private val albero: Uri) : Cartella {
    private val resolver = context.contentResolver
    private val radice = DocumentsContract.getTreeDocumentId(albero)
    private val id = HashMap<String, String>().apply { put("", radice) }

    private fun uri(id: String): Uri = DocumentsContract.buildDocumentUriUsingTree(albero, id)

    /** Da Android 11 una cartella eliminata può risultare vuota invece di dare errore. */
    fun controlla() {
        val viva = runCatching { resolver.query(uri(radice), arrayOf(Document.COLUMN_DOCUMENT_ID), null, null, null)?.use { it.moveToFirst() } }.getOrNull()
        if (viva != true) throw CartellaPersa("La cartella non è raggiungibile: spostata, eliminata o senza permesso.")
    }

    private fun figli(percorso: String, idCartella: String): List<Voce> = try {
        resolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(albero, idCartella),
            arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED), null, null, null)?.use { c ->
            buildList {
                while (c.moveToNext()) {
                    val nome = c.getString(1) ?: continue
                    id[unisci(percorso, nome)] = c.getString(0)
                    add(Voce(nome, c.getString(2) == Document.MIME_TYPE_DIR, c.getLong(3), c.getLong(4)))
                }
            }
        } ?: throw CartellaPersa("La cartella non risponde.")
    } catch (e: CartellaPersa) { throw e } catch (e: Exception) { throw CartellaPersa("La cartella non è raggiungibile: spostata, eliminata o senza permesso.", e) }

    private fun unisci(a: String, b: String) = if (a.isEmpty()) b else "$a/$b"

    /** Sempre dal disco: Syncthing può aver cambiato la cartella nel frattempo. */
    private fun trova(percorso: String): String? {
        if (percorso.isEmpty()) return radice
        val sopra = percorso.substringBeforeLast('/', ""); val nome = percorso.substringAfterLast('/')
        val p = id[sopra] ?: trova(sopra) ?: return null
        id.remove(percorso)
        return if (figli(sopra, p).any { it.nome == nome }) id[percorso] else null
    }

    override fun elenco(percorso: String): List<Voce> {
        val i = (if (percorso.isEmpty()) radice else trova(percorso)) ?: return emptyList()
        return figli(percorso, i)
    }

    override fun apri(percorso: String): InputStream? {
        val i = id[percorso] ?: trova(percorso) ?: return null
        return try { resolver.openInputStream(uri(i)) }
        catch (_: FileNotFoundException) { null } catch (_: IllegalArgumentException) { null }
        catch (e: SecurityException) { throw CartellaPersa("Il permesso alla cartella è stato tolto.", e) }
    }

    private fun creaDocumento(percorso: String, tipo: String): String {
        val sopra = percorso.substringBeforeLast('/', ""); val nome = percorso.substringAfterLast('/')
        val p = trova(sopra) ?: creaDocumento(sopra, Document.MIME_TYPE_DIR)
        val u = try { DocumentsContract.createDocument(resolver, uri(p), tipo, nome) } catch (e: SecurityException) { throw CartellaPersa("Il permesso alla cartella è stato tolto.", e) }
            ?: throw IOException("Impossibile creare $nome")
        val nuovo = DocumentsContract.getDocumentId(u)
        val vero = nomeDi(nuovo)
        if (vero != nome) { runCatching { DocumentsContract.deleteDocument(resolver, u) }; throw IOException("Android ha creato «$vero» invece di «$nome»") }
        id[percorso] = nuovo
        return nuovo
    }

    private fun nomeDi(i: String) = resolver.query(uri(i), arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }

    override fun crea(percorso: String, scrivi: (OutputStream) -> Unit) {
        // Un tipo generico evita che Android aggiunga un'estensione al nome.
        val i = creaDocumento(percorso, "application/octet-stream")
        (resolver.openFileDescriptor(uri(i), "w") ?: throw IOException("Impossibile scrivere")).use { d ->
            FileOutputStream(d.fileDescriptor).also { o -> scrivi(o); o.flush(); runCatching { o.fd.sync() } }
        }
    }

    override fun rinomina(percorso: String, nome: String): String {
        val i = id[percorso] ?: trova(percorso) ?: throw FileNotFoundException(percorso)
        val u = DocumentsContract.renameDocument(resolver, uri(i), nome) ?: throw IOException("Impossibile rinominare")
        id.remove(percorso)
        val nuovo = DocumentsContract.getDocumentId(u)
        val vero = nomeDi(nuovo) ?: throw IOException("Il file rinominato non si trova")
        id[unisci(percorso.substringBeforeLast('/', ""), vero)] = nuovo
        return vero
    }

    override fun cancella(percorso: String) {
        val i = trova(percorso) ?: return
        try { DocumentsContract.deleteDocument(resolver, uri(i)) } catch (_: FileNotFoundException) {} catch (_: IllegalArgumentException) {}
        catch (e: SecurityException) { throw CartellaPersa("Il permesso alla cartella è stato tolto.", e) }
        id.remove(percorso)
    }

    /** Il percorso vero, quando la cartella sta nella memoria del telefono o in una scheda SD. */
    val percorso: String? = if (albero.authority != "com.android.externalstorage.documents") null else {
        val volume = radice.substringBefore(':')
        "${if (volume == "primary") "/storage/emulated/0" else "/storage/$volume"}/${radice.substringAfter(':', "")}".trimEnd('/')
    }

    /** Le tracce di Syncthing. Le cartelle superiori sono fuori dal permesso: si guarda solo se il segnale esiste, quando Android lo dice. */
    fun segnali(): Segnali {
        val qui = elenco("")
        val s = qui.firstOrNull { it.nome == Segnali.SEGNALE }
        val cima = radice.substringBefore(':').let { if (it == "primary") "/storage/emulated/0" else "/storage/$it" }
        return Segnali(
            segnale = s != null || (percorso != null && Segnali.sopra(File(percorso), File(cima))),
            sopra = s == null,
            idCartella = if (s?.cartella == true) runCatching { elenco(Segnali.SEGNALE).filter { !it.cartella && it.nome.startsWith("syncthing-folder-") && it.dimensione <= 4096 }
                .firstNotNullOfOrNull { f -> apri("${Segnali.SEGNALE}/${f.nome}")?.use { Segnali.idCartella(String(it.readBytes())) } } }.getOrNull() else null,
            versioni = qui.any { it.nome == Segnali.VERSIONI },
        )
    }
}
