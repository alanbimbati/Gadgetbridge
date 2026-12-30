/*  Copyright (C) 2026 Alan Bimbati

    This file is part of Ortix Smartwatch, a modified version of Gadgetbridge.

    Ortix Smartwatch is free software: you can redistribute it and/or modify
    it under the terms of the GNU Affero General Public License as published
    by the Free Software Foundation, either version 3 of the License, or
    (at your option) any later version. It comes WITHOUT ANY WARRANTY.
    See <https://www.gnu.org/licenses/>. */
package it.ortix.smartwatch

import android.net.Uri
import it.ortix.centro.CentroOrtix
import it.ortix.centro.CentroOrtix.Codici
import it.ortix.smartwatch.sync.CasoOrtix
import it.ortix.smartwatch.sync.Ortix
import it.ortix.smartwatch.sync.Sincro
import it.ortix.smartwatch.sync.TestiOrtix
import nodomain.freeyourgadget.gadgetbridge.GBApplication
import nodomain.freeyourgadget.gadgetbridge.test.TestBase
import org.junit.Assert.*
import org.junit.Test

/** Lo stato di Ortix (contratto 2): i casi e le parole, senza Ortix installato. Dati solo finti. */
class OrtixTest : TestBase() {
    private val percorso = "/storage/emulated/0/Ortix/Smartwatch"
    private val albero = Uri.parse("content://it.ortix.file.cartelle/tree/it.astrobridge.app%3A")

    private fun stato(codice: String, spiegazione: String = "", assegnata: Boolean = true, disponibile: Boolean = true, conflitti: Int = 0) =
        CentroOrtix.Stato(disponibile, codice, spiegazione, percorso.takeIf { assegnata }, albero.takeIf { assegnata }, 0L, conflitti)

    private fun vista(s: CentroOrtix.Stato?, contratto: Int = 2, dispositivi: List<CentroOrtix.Dispositivo> = emptyList(), conflitti: List<CentroOrtix.Conflitto> = emptyList()) =
        Ortix.componi(true, contratto, s, dispositivi, conflitti)

    @Test fun senzaOrtixSiDiceCheServe() {
        val v = Ortix.componi(false, 0, null, emptyList(), emptyList())
        assertEquals(CasoOrtix.MANCA, v.caso)
        assertEquals("Per tenere questi dati uguali sui tuoi dispositivi serve l'app Ortix.", v.titolo)
        assertFalse(v.pronto); assertFalse(v.assegnata); assertFalse(v.condivisa)
        assertNull(v.spiegazione)
    }

    @Test fun installatoMaMutoNonMostraLaFraseDiOrtix() {
        val frase = "Ortix è una versione vecchia o non riconosce quest'app."
        val casi = listOf(
            vista(null, contratto = 0),
            vista(stato(Codici.NON_DISPONIBILE, frase, assegnata = false, disponibile = false)),
            vista(stato(Codici.AGGIORNATA), contratto = 0),
        )
        for (v in casi) {
            assertEquals(CasoOrtix.NON_RISPONDE, v.caso)
            assertEquals("Ortix non risponde. Aprilo una volta e torna qui; se non basta, aggiornalo.", v.titolo)
            assertNull(v.spiegazione)
            assertFalse(v.assegnata)
        }
    }

    @Test fun ogniCodiceHaIlTitoloDellaGuida() {
        val attesi = mapOf(
            Codici.NON_ASSEGNATA to "Nessuna cartella",
            Codici.NON_COLLEGATA to "Non collegata",
            Codici.COLLEGATA to "Condivisa · in attesa",
            Codici.IN_CORSO to "Sincronizzazione in corso",
            Codici.AGGIORNATA to "✓ Sincronizzata",
            Codici.SPENTO to "Sincronizzazione spenta",
            Codici.ATTESA to "Sincronizzazione in attesa",
            Codici.ERRORE to "Problema con la sincronizzazione",
            Codici.IGNORATA to "Esclusa dalla sincronizzazione",
            Codici.SCONOSCIUTO to "Stato non disponibile",
            "codice_di_domani" to "Stato non disponibile",
        )
        for ((codice, titolo) in attesi) assertEquals(codice, titolo, vista(stato(codice)).titolo)
        // «Sincronizzata» si scrive solo con «aggiornata».
        assertEquals(listOf(Codici.AGGIORNATA), attesi.filterValues { "Sincronizzata" in it }.keys.toList())
    }

    @Test fun laSpiegazioneEQuellaDiOrtixTranneQuandoRipeteIlTitolo() {
        val nuova = "Resta solo su questo telefono. Per averla anche sugli altri dispositivi, condividila in Ortix."
        assertEquals(nuova, vista(stato(Codici.NON_COLLEGATA, nuova)).spiegazione)
        assertNull(vista(stato(Codici.NON_COLLEGATA, "Non collegata")).spiegazione)
        assertNull(vista(stato(Codici.AGGIORNATA, "  ")).spiegazione)
        assertEquals("Aspetta il Wi-Fi.", vista(stato(Codici.ATTESA, "Aspetta il Wi-Fi.")).spiegazione)
    }

    @Test fun assegnataECondivisaSeguonoIlCodice() {
        val nessuna = vista(stato(Codici.NON_ASSEGNATA, assegnata = false))
        assertTrue(nessuna.pronto); assertFalse(nessuna.assegnata); assertFalse(nessuna.condivisa)
        assertNull(nessuna.uri)

        val sola = vista(stato(Codici.NON_COLLEGATA))
        assertTrue(sola.assegnata); assertFalse(sola.condivisa)
        assertEquals(percorso, sola.percorso); assertEquals(albero, sola.uri)

        for (codice in listOf(Codici.COLLEGATA, Codici.IN_CORSO, Codici.AGGIORNATA, Codici.ATTESA, Codici.SPENTO, Codici.ERRORE))
            assertTrue(codice, vista(stato(codice)).condivisa)
    }

    @Test fun iDispositiviHannoLeTreFrasi() {
        val v = vista(stato(Codici.IN_CORSO), dispositivi = listOf(
            CentroOrtix.Dispositivo("Telefono finto", true, true, 0L),
            CentroOrtix.Dispositivo("Portatile finto", true, false, 0L),
            CentroOrtix.Dispositivo("Tablet finto", false, false, 0L),
        ))
        assertEquals(listOf(
            "Telefono finto: allineato adesso",
            "Portatile finto: collegato, non ancora allineato",
            "Tablet finto: non collegato",
        ), v.dispositivi)
    }

    @Test fun iConflittiSiContanoESiElencano() {
        assertEquals("1 conflitto", TestiOrtix.conflitti(1))
        assertEquals("3 conflitti", TestiOrtix.conflitti(3))

        assertEquals(0, vista(stato(Codici.AGGIORNATA)).numeroConflitti)
        val v = vista(stato(Codici.AGGIORNATA, conflitti = 1), conflitti = listOf(
            CentroOrtix.Conflitto("passi.sync-conflict-20260101-000000-FINTO.json", "passi.json", 10L, 0L),
        ))
        assertEquals(1, v.numeroConflitti)
        assertEquals(listOf("passi.sync-conflict-20260101-000000-FINTO.json – passi.json"), v.conflitti)
        // Il conto di Ortix vale anche se l'elenco non è arrivato.
        assertEquals(2, vista(stato(Codici.AGGIORNATA, conflitti = 2)).numeroConflitti)
    }

    @Test fun laCartellaDiOrtixSiRiconosceDallAutorita() {
        assertTrue(Ortix.nostra(albero))
        assertFalse(Ortix.nostra(Uri.parse("content://com.android.externalstorage.documents/tree/primary%3AOrtix%2FSmartwatch")))
        assertFalse(Ortix.nostra(null))
    }

    @Test fun senzaOrtixLAppRestaComePrima() {
        val ctx = GBApplication.getContext()
        val v = Ortix.leggi(ctx)
        assertEquals(CasoOrtix.MANCA, v.caso)
        val s = Sincro(ctx)
        assertFalse(s.conOrtix)
        // Una vista senza cartella non si può adottare.
        assertFalse(s.usaOrtix(v))
        assertFalse(s.conOrtix)
    }

    /** Su Android 7-9 SQLiteOpenHelper non è AutoCloseable: senza Closeable «use» fa cadere l'app compilata. */
    @Test fun loStatoSiChiudeAncheSuAndroidVecchi() {
        assertTrue(java.io.Closeable::class.java.isAssignableFrom(it.ortix.smartwatch.sync.Stato::class.java))
    }
}
