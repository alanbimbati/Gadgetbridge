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
import android.content.SharedPreferences
import android.net.Uri
import androidx.core.content.edit
import it.ortix.centro.CentroOrtix
import it.ortix.centro.CentroOrtix.Codici

/** Che cosa si può dire di Ortix in questo momento. */
enum class CasoOrtix { MANCA, NON_RISPONDE, PRONTO }

/**
 * Lo stato letto da Ortix, già con le parole da mostrare. I testi sono quelli del contratto 2,
 * uguali in tutte le app Ortix: non vanno cambiati qui.
 */
data class VistaOrtix(
    val caso: CasoOrtix,
    val codice: String = Codici.NON_DISPONIBILE,
    /** La frase scritta da Ortix, o null quando non va mostrata. */
    val spiegazione: String? = null,
    val percorso: String? = null,
    val uri: Uri? = null,
    val dispositivi: List<String> = emptyList(),
    val numeroConflitti: Int = 0,
    val conflitti: List<String> = emptyList(),
) {
    val pronto get() = caso == CasoOrtix.PRONTO
    val assegnata get() = pronto && percorso != null
    /** Condivisa con almeno un altro dispositivo, per quanto ne sa Ortix. */
    val condivisa get() = assegnata && codice != Codici.NON_COLLEGATA && codice != Codici.NON_ASSEGNATA
    val titolo get() = when (caso) {
        CasoOrtix.MANCA -> TestiOrtix.MANCA
        CasoOrtix.NON_RISPONDE -> TestiOrtix.NON_RISPONDE
        CasoOrtix.PRONTO -> TestiOrtix.titolo(codice)
    }
}

object TestiOrtix {
    const val SEZIONE = "Sincronizzazione"
    const val MANCA = "Per tenere questi dati uguali sui tuoi dispositivi serve l'app Ortix."
    const val NON_RISPONDE = "Ortix non risponde. Aprilo una volta e torna qui; se non basta, aggiornalo."
    const val NON_APERTO = "Non sono riuscito ad aprire Ortix. Aprilo e riprova."
    const val NON_COPIA = "Non è una copia di sicurezza: quello che elimini qui sparisce anche di là."
    const val USA = "Usa la cartella di Ortix"
    const val CONDIVIDI = "Condividi"
    const val REVOCA = "Smetti di condividere"
    const val APRI = "Apri Ortix"
    const val TOLTA = "In Ortix questa cartella non è più assegnata a Ortix Smartwatch. I file restano dove sono."

    fun titolo(codice: String) = when (codice) {
        Codici.NON_ASSEGNATA -> "Nessuna cartella"
        Codici.NON_COLLEGATA -> "Non collegata"
        Codici.COLLEGATA -> "Condivisa · in attesa"
        Codici.IN_CORSO -> "Sincronizzazione in corso"
        Codici.AGGIORNATA -> "✓ Sincronizzata"
        Codici.SPENTO -> "Sincronizzazione spenta"
        Codici.ATTESA -> "Sincronizzazione in attesa"
        Codici.ERRORE -> "Problema con la sincronizzazione"
        Codici.IGNORATA -> "Esclusa dalla sincronizzazione"
        else -> "Stato non disponibile"
    }

    fun dispositivo(d: CentroOrtix.Dispositivo) = "${d.nome}: " + when {
        d.aggiornato -> "allineato adesso"
        d.collegato -> "collegato, non ancora allineato"
        else -> "non collegato"
    }

    fun conflitti(n: Int) = if (n == 1) "1 conflitto" else "$n conflitti"
}

object Ortix {
    /** L'autorità dei documenti con cui Ortix dà accesso alla cartella assegnata. */
    const val CARTELLE = "it.ortix.file.cartelle"
    private const val PERMESSI = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

    fun nostra(uri: Uri?) = uri?.authority == CARTELLE

    /** Parla con un altro processo: mai sul thread principale. Non lancia eccezioni. */
    fun leggi(context: Context): VistaOrtix {
        val centro = CentroOrtix(context)
        val installato = CentroOrtix.impronta(context, CentroOrtix.PACCHETTO) != null
        val contratto = if (installato) centro.contratto() else 0
        if (contratto == 0) return componi(installato, contratto, null, emptyList(), emptyList())
        val stato = centro.stato()
        val dentro = stato.disponibile && stato.assegnata
        return componi(true, contratto, stato, if (dentro) centro.dispositivi() else emptyList(), if (dentro && stato.conflitti > 0) centro.conflitti() else emptyList())
    }

    fun componi(installato: Boolean, contratto: Int, stato: CentroOrtix.Stato?, dispositivi: List<CentroOrtix.Dispositivo>, conflitti: List<CentroOrtix.Conflitto>): VistaOrtix {
        if (!installato) return VistaOrtix(CasoOrtix.MANCA)
        // La frase di Ortix per «non disponibile» parla di versione vecchia: se basta aprirlo, non va mostrata.
        if (contratto == 0 || stato == null || !stato.disponibile) return VistaOrtix(CasoOrtix.NON_RISPONDE)
        return VistaOrtix(
            CasoOrtix.PRONTO, stato.codice,
            // Ortix 0.9.0 manda per «non collegata» le stesse parole del titolo.
            stato.spiegazione.trim().takeIf { it.isNotEmpty() && it != TestiOrtix.titolo(stato.codice) },
            stato.percorso, stato.uri, dispositivi.map(TestiOrtix::dispositivo),
            maxOf(stato.conflitti, conflitti.size), conflitti.map { "${it.copia} – ${it.originale}" },
        )
    }

    /** Tiene l'accesso anche dopo un riavvio. Falso se Ortix non lo ha (più) dato. */
    fun tieni(context: Context, uri: Uri) = try { context.contentResolver.takePersistableUriPermission(uri, PERMESSI); true } catch (_: SecurityException) { false }
}

/**
 * La cartella assegnata da Ortix, letta e scritta con l'accesso che Ortix dà a quest'app. L'Uri è sempre lo
 * stesso: se in Ortix la cartella cambia, cambia ciò che c'è dietro, e [aggiorna] se ne accorge dal percorso.
 */
class CollegamentoOrtix(private val context: Context, private val albero: Uri, private val prefs: SharedPreferences) : Collegamento {
    private val saf = CartellaSaf(context, albero)

    /** Null se Ortix non risponde: allora vale l'accesso già salvato, finché funziona. */
    private fun chiedi(): CentroOrtix.Stato? {
        val centro = CentroOrtix(context)
        val stato = centro.stato().takeIf { it.disponibile } ?: return null
        if (!stato.assegnata) throw CartellaPersa(TestiOrtix.TOLTA)
        // Ortix rinnova l'accesso a ogni lettura; qui lo si rende di nuovo stabile.
        centro.accesso(stato); Ortix.tieni(context, albero)
        return stato
    }

    override fun cartella(): Cartella { chiedi(); return saf.also { it.controlla() } }

    /** Da chiamare prima di un giro: vero se dietro l'Uri c'è ora un'altra cartella, e i file vanno riletti tutti. */
    fun aggiorna(): Boolean {
        val adesso = chiedi()?.percorso ?: return false
        val prima = prefs.getString(PERCORSO, null)
        if (prima == adesso) return false
        prefs.edit(commit = true) { putString(PERCORSO, adesso) }
        return prima != null
    }

    override val percorso get() = prefs.getString(PERCORSO, null)
    override fun segnali() = Segnali()
    // Lo stato lo dà Ortix, con le sue parole: vedi [Ortix.leggi].
    override fun stato(recenti: List<Recente>) = StVista()

    companion object { const val PERCORSO = "percorso_ortix" }
}
