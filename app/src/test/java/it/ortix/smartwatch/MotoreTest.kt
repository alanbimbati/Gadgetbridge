/*  Copyright (C) 2026 Alan Bimbati

    This file is part of Ortix Smartwatch, a modified version of Gadgetbridge.

    Ortix Smartwatch is free software: you can redistribute it and/or modify
    it under the terms of the GNU Affero General Public License as published
    by the Free Software Foundation, either version 3 of the License, or
    (at your option) any later version. It comes WITHOUT ANY WARRANTY.
    See <https://www.gnu.org/licenses/>. */
package it.ortix.smartwatch

import it.ortix.smartwatch.sync.FileRotto
import it.ortix.smartwatch.sync.Formato
import it.ortix.smartwatch.sync.Nomi
import nodomain.freeyourgadget.gadgetbridge.test.TestBase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.TimeZone

class MotoreTest : TestBase() {
    @get:Rule val temp = TemporaryFolder()
    private lateinit var comune: CartellaFinta
    private lateinit var a: TelefonoFinto
    private lateinit var b: TelefonoFinto

    @Before fun prepara() {
        comune = CartellaFinta(temp.newFolder("cartella"))
        a = TelefonoFinto("telefono-a", temp.root, comune); b = TelefonoFinto("telefono-b", temp.root, comune)
    }

    private fun tutti() = comune.radice.walk().filter { it.isFile }.toList()
    private fun riempi(t: TelefonoFinto = a): Long { val d = t.orologio(); for (h in 0..23) t.misura(d, "2026-03-09T%02d:00:00Z".format(h), 100 + h); t.ossigeno(d, "2026-03-09T10:00:00Z", 97); return d }

    @Test fun esportaInTestoLeggibile() {
        riempi()
        assertEquals(1, a.giro().fileScritti)
        val righe = a.file("2026-03-09").readLines()
        assertTrue(righe[0].contains("\"giorno\":\"2026-03-09\"") && righe[0].contains("\"fuso\":\"UTC\""))
        assertTrue(righe.any { it.startsWith("[\"10:00:00\",") && it.contains(",110,") })
        val f = Formato.leggi(a.file("2026-03-09").readBytes())
        assertEquals(25, f.sezioni.sumOf { it.righe.size })
        assertTrue(File(comune.radice, "dati/telefono-a/LEGGIMI.txt").readText().contains("dati di salute"))
        assertTrue(tutti().none { it.name.startsWith(".") })
    }

    @Test fun unisceSenzaDoppioniESenzaCambiareIValoriLocali() {
        riempi(); a.giro()
        val d = b.orologio(); b.misura(d, "2026-03-09T10:00:00Z", 999); b.misura(d, "2026-03-09T10:30:00Z", 7)
        val e = b.giro()
        assertEquals(24, e.aggiunte)
        assertEquals(25, b.conta("AK102_ACTIVITY_SAMPLE"))
        assertEquals(999, b.numero("SELECT STEPS FROM AK102_ACTIVITY_SAMPLE WHERE TIMESTAMP=${ms("2026-03-09T10:00:00Z") / 1000}"))
        // Il primo telefono riceve solo la misura che non aveva, e tiene il proprio valore.
        assertEquals(1, a.giro().aggiunte)
        assertEquals(110, a.numero("SELECT STEPS FROM AK102_ACTIVITY_SAMPLE WHERE TIMESTAMP=${ms("2026-03-09T10:00:00Z") / 1000}"))
        // Poi tutto è fermo: nessuna aggiunta e nessuna scrittura, su entrambi.
        b.giro(); a.giro(); comune.modifiche.clear()
        for (t in listOf(a, b, a, b)) t.giro().let { assertEquals(0, it.aggiunte); assertEquals(0, it.fileScritti) }
        assertTrue(comune.modifiche.toString(), comune.modifiche.isEmpty())
        // Rileggere tutto non crea doppioni.
        assertEquals(0, b.giro(tutto = true).aggiunte)
    }

    @Test fun lOrologioDellAltroTelefonoCompareUnaVoltaSola() {
        riempi(); a.giro()
        assertEquals(1, b.giro().orologiNuovi)
        assertEquals("AK102", b.testo("SELECT TYPE_NAME FROM DEVICE")); assertEquals("Polso", b.testo("SELECT ALIAS FROM DEVICE"))
        assertEquals(0, b.giro().orologiNuovi); assertEquals(1, b.conta("DEVICE"))
    }

    @Test fun ilTelefonoCheHaMandatoUnValoreParzialePuoCompletarlo() {
        val d = a.orologio(); a.misura(d, "2026-03-10T11:00:00Z", 40); a.giro(); b.giro()
        a.misura(d, "2026-03-10T11:00:00Z", 300); a.giro()
        assertEquals(1, b.giro().corrette)
        assertEquals(300, b.numero("SELECT STEPS FROM AK102_ACTIVITY_SAMPLE"))
        // Un valore cambiato qui, invece, resta.
        b.misura(b.id, "2026-03-10T11:00:00Z", 555)
        a.misura(d, "2026-03-10T11:00:00Z", 310); a.giro()
        assertEquals(0, b.giro().corrette); assertEquals(555, b.numero("SELECT STEPS FROM AK102_ACTIVITY_SAMPLE"))
        a.giro(); assertEquals(310, a.numero("SELECT STEPS FROM AK102_ACTIVITY_SAMPLE"))
    }

    @Test fun allenamentiConTracciaENumeriDiversi() {
        val gpx = File(a.privata, "corsa.gpx").apply { writeText("<gpx>prova</gpx>") }
        val d = a.orologio(); a.allenamento(d, "2026-03-08T07:00:00Z", "Corsa", gpx.path)
        b.allenamento(b.orologio(), "2026-01-01T07:00:00Z", "Altro")
        a.giro(); assertEquals(1, b.giro().aggiunte)
        val qui = File(b.testo("SELECT GPX_TRACK FROM BASE_ACTIVITY_SUMMARY WHERE NAME='Corsa'")!!)
        assertTrue(qui.path.startsWith(b.privata.path)); assertEquals("<gpx>prova</gpx>", qui.readText())
        assertTrue("nessun percorso del telefono nei file", tutti().filter { it.extension == "jsonl" }.none { it.readText().contains(a.privata.path) })
        a.giro(); assertEquals(2, a.conta("BASE_ACTIVITY_SUMMARY")); assertEquals(0, b.giro().aggiunte)
        // Rinominato da chi l'ha mandato: arriva, e la traccia resta.
        a.db.execSQL("UPDATE BASE_ACTIVITY_SUMMARY SET NAME='Corsa lunga' WHERE NAME='Corsa'"); a.giro()
        assertEquals(1, b.giro().corrette); assertEquals("Corsa lunga", b.testo("SELECT NAME FROM BASE_ACTIVITY_SUMMARY WHERE START_TIME=${ms("2026-03-08T07:00:00Z")}"))
        assertTrue(File(b.testo("SELECT GPX_TRACK FROM BASE_ACTIVITY_SUMMARY WHERE NAME='Corsa lunga'")!!).isFile)
    }

    @Test fun allegatoNonAncoraArrivato() {
        val gpx = File(a.privata, "corsa.gpx").apply { writeText("traccia") }
        val d = riempi(); a.allenamento(d, "2026-03-09T07:00:00Z", "Corsa", gpx.path); a.giro()
        val allegato = tutti().single { it.parentFile!!.name == "allegati" }
        val buono = allegato.readBytes(); allegato.writeText("tra")
        val e = b.giro()
        assertEquals(1, e.inAttesa); assertEquals(0, b.conta("BASE_ACTIVITY_SUMMARY")); assertEquals(24, b.conta("AK102_ACTIVITY_SAMPLE"))
        allegato.writeBytes(buono)
        b.giro().let { assertEquals(1, it.aggiunte); assertEquals(0, it.inAttesa) }
        assertEquals(1, b.conta("BASE_ACTIVITY_SUMMARY"))
    }

    @Test fun iDettagliSeguonoIlNumeroLocaleDelPadre() {
        val d = a.orologio()
        fun huawei(t: TelefonoFinto, dev: Long, quando: String, n: Int): Long = t.metti("HUAWEI_WORKOUT_SUMMARY_SAMPLE", "DEVICE_ID" to dev, "USER_ID" to 1, "WORKOUT_NUMBER" to n, "START_TIMESTAMP" to ms(quando) / 1000, "END_TIMESTAMP" to ms(quando) / 1000 + 60, "WORKOUT_ID" to null)
        val w = huawei(a, d, "2026-03-09T07:00:00Z", 5)
        for (i in 0..2) a.metti("HUAWEI_WORKOUT_PACE_SAMPLE", "WORKOUT_ID" to w, "PACE_INDEX" to i, "DISTANCE" to i, "TYPE" to 0, "PACE" to 300 + i)
        val db = b.orologio(); huawei(b, db, "2026-02-01T07:00:00Z", 1); huawei(b, db, "2026-02-02T07:00:00Z", 2)
        a.giro(); b.giro()
        val mio = b.numero("SELECT WORKOUT_ID FROM HUAWEI_WORKOUT_SUMMARY_SAMPLE WHERE WORKOUT_NUMBER=5")
        assertTrue(mio != w); assertEquals(3, b.numero("SELECT COUNT(*) FROM HUAWEI_WORKOUT_PACE_SAMPLE WHERE WORKOUT_ID=$mio"))
        assertEquals(0, b.giro(tutto = true).aggiunte)
    }

    @Test fun ciòCheSiCancellaQuiNonTorna() {
        val d = a.orologio(); a.allenamento(d, "2026-03-09T07:00:00Z", "Uno"); a.allenamento(d, "2026-03-09T09:00:00Z", "Due"); a.giro(); b.giro()
        b.db.execSQL("DELETE FROM BASE_ACTIVITY_SUMMARY WHERE NAME='Uno'")
        a.misura(d, "2026-03-09T11:00:00Z", 5); a.giro(); b.giro()
        assertEquals(1, b.conta("BASE_ACTIVITY_SUMMARY")); assertEquals("l'altro telefono lo tiene", 2, a.conta("BASE_ACTIVITY_SUMMARY"))
        // Tolto l'orologio, non torna; «Rileggi tutto» lo riporta.
        b.db.execSQL("DELETE FROM BASE_ACTIVITY_SUMMARY"); b.db.execSQL("DELETE FROM AK102_ACTIVITY_SAMPLE"); b.db.execSQL("DELETE FROM DEVICE")
        b.giro(); assertEquals(0, b.conta("DEVICE"))
        b.giro(tutto = true); assertEquals(1, b.conta("DEVICE")); assertEquals(2, b.conta("BASE_ACTIVITY_SUMMARY"))
    }

    @Test fun orologioToltoEAbbinatoDiNuovoRiprendeLaStoria() {
        riempi(); a.giro(); b.giro()
        b.db.execSQL("DELETE FROM AK102_ACTIVITY_SAMPLE"); b.db.execSQL("DELETE FROM GENERIC_SPO2_SAMPLE"); b.db.execSQL("DELETE FROM DEVICE"); b.giro()
        b.orologio(); b.giro()
        assertEquals(24, b.conta("AK102_ACTIVITY_SAMPLE"))
    }

    @Test fun databaseSvuotatoRilegge() {
        riempi(); a.giro()
        for (t in listOf("AK102_ACTIVITY_SAMPLE", "GENERIC_SPO2_SAMPLE", "DEVICE")) a.db.execSQL("DELETE FROM $t")
        a.stato.azzera(); a.giro()
        assertEquals(24, a.conta("AK102_ACTIVITY_SAMPLE")); assertEquals(1, a.conta("DEVICE")); assertTrue(a.file("2026-03-09").isFile)
    }

    @Test fun conflittoNellaPropriaCartella() {
        val d = riempi(); a.giro()
        val buono = a.file("2026-03-09"); val vecchio = buono.readBytes()
        a.misura(d, "2026-03-09T23:30:00Z", 50); a.giro()
        val conflitto = File(buono.parentFile, "2026-03-09.sync-conflict-20260310-101112-ABCDEFG.jsonl").apply { writeBytes(vecchio) }
        a.db.execSQL("DELETE FROM AK102_ACTIVITY_SAMPLE WHERE TIMESTAMP=${ms("2026-03-09T03:00:00Z") / 1000}")
        val e = a.giro()
        assertEquals(1, e.conflittiUniti); assertFalse(conflitto.exists()); assertEquals(25, a.conta("AK102_ACTIVITY_SAMPLE"))
        assertEquals(26, Formato.leggi(buono.readBytes()).sezioni.sumOf { it.righe.size })
    }

    @Test fun conflittoDiUnAltroTelefonoSiUnisceESiLascia() {
        riempi(); a.giro()
        val f = a.file("2026-03-09"); val c = File(f.parentFile, "2026-03-09.sync-conflict-20260310-101112-ABCDEFG.jsonl"); f.renameTo(c)
        assertEquals(1, b.giro().conflittiUniti); assertEquals(24, b.conta("AK102_ACTIVITY_SAMPLE")); assertTrue(c.exists())
        assertEquals(0, b.giro().fileLetti)
    }

    @Test fun conflittoRottoNonSiButta() {
        riempi(); a.giro()
        val c = File(a.file("2026-03-09").parentFile, "2026-03-09.sync-conflict-20260310-101112-ABCDEFG.jsonl").apply { writeText("{\"formato\":") }
        assertEquals(1, a.giro().rotti.size); assertTrue(c.exists())
    }

    @Test fun ignoraVersioniETemporaneiESegnali() {
        riempi(); a.giro()
        val f = a.file("2026-03-09").readBytes(); File(comune.radice, "dati").deleteRecursively()
        for (p in listOf(".stversions/dati/telefono-a/AA-BB-CC-00-00-01/2026/2026-03-09.jsonl", "dati/.stversions/AA-BB-CC-00-00-01/2026/2026-03-09.jsonl", "dati/x/AA-BB-CC-00-00-01/2026/.syncthing.2026-03-09.jsonl.tmp", "dati/x/AA-BB-CC-00-00-01/2026/~syncthing~2026-03-09.jsonl.tmp", ".stfolder/x"))
            File(comune.radice, p).run { parentFile!!.mkdirs(); writeBytes(f) }
        b.giro().let { assertEquals(0, it.fileLetti); assertEquals(0, it.rotti.size) }
        assertEquals(5, tutti().size)
    }

    @Test fun fileTroncatiOModificatiNonEntranoMai() {
        riempi(); a.giro()
        val f = a.file("2026-03-09"); val b0 = f.readBytes()
        // Ogni taglio, a passi irregolari, e un solo carattere cambiato.
        for (n in (0 until b0.size step 37) + (b0.size - 1)) assertThrows("taglio a $n", FileRotto::class.java) { Formato.leggi(b0.copyOf(n)) }
        assertThrows(FileRotto::class.java) { Formato.leggi(b0.copyOf().also { it[200] = (it[200] + 1).toByte() }) }
        f.writeBytes(b0.copyOf(b0.size / 2))
        b.giro().let { assertEquals(1, it.rotti.size); assertEquals(0, it.aggiunte) }
        assertEquals(0, b.conta("AK102_ACTIVITY_SAMPLE"))
        f.writeBytes(b0); assertEquals(25, b.giro().aggiunte)
        // Il proprio file rovinato si rifà dal database.
        f.writeBytes(b0.copyOf(100)); a.giro(); assertTrue(f.readBytes().contentEquals(b0))
    }

    @Test fun scritturaInterrottaInOgniPunto() {
        for (punto in listOf("crea", "creato", "cancella", "rinomina")) {
            val base = temp.newFolder("i-$punto"); val c = CartellaFinta(File(base, "c").apply { mkdirs() }); val t = TelefonoFinto("t", base, c)
            val d = riempi(t); t.giro(); t.misura(d, "2026-03-09T23:45:00Z", 9)
            // L'app muore qui: nessuna pulizia successiva può girare.
            var morta = false
            c.prima = { che, p -> if (morta || (che == punto && "2026-03-09" in p)) { morta = true; throw IOException("spenta") } }
            assertThrows(IOException::class.java) { t.giro() }
            c.prima = { _, _ -> }
            // In nessun momento c'è un file incompleto con il nome buono.
            if (t.file("2026-03-09").exists()) Formato.leggi(t.file("2026-03-09").readBytes())
            t.giro()
            assertEquals(26, Formato.leggi(t.file("2026-03-09").readBytes()).sezioni.sumOf { it.righe.size })
            assertTrue(punto, c.radice.walk().none { Nomi.nostroTemporaneo(it.name) || it.name.endsWith("(1)") })
            t.stato.close(); t.db.close()
        }
    }

    @Test fun interruzioneChiestaRiprende() {
        val d = a.orologio(); for (g in 1..9) a.misura(d, "2026-03-0${g}T10:00:00Z", g)
        var n = 0; val e = a.giro { n++ > 5 }
        assertTrue(e.interrotto && e.fileScritti in 1..8)
        assertEquals(9, e.fileScritti + a.giro().fileScritti)
    }

    @Test fun iGiorniSonoUtcConQualsiasiFuso() {
        val prima = TimeZone.getDefault()
        try {
            val d = a.orologio()
            // Mezzanotte UTC, cambio d'ora europeo, e l'ultimo secondo del giorno.
            for (q in listOf("2026-03-28T23:59:59Z", "2026-03-29T00:00:00Z", "2026-03-29T01:30:00Z", "2026-10-25T00:30:00Z", "2026-10-25T01:30:00Z")) a.misura(d, q, 1)
            a.adesso = ms("2026-10-26T12:00:00Z"); b.adesso = a.adesso
            TimeZone.setDefault(TimeZone.getTimeZone("Pacific/Auckland")); a.giro()
            val scritti = tutti().filter { it.extension == "jsonl" }.associate { it.name to it.readText() }
            assertEquals(setOf("2026-03-28.jsonl", "2026-03-29.jsonl", "2026-10-25.jsonl"), scritti.keys)
            assertTrue(scritti.getValue("2026-03-28.jsonl").contains("\"23:59:59\"") && scritti.getValue("2026-03-29.jsonl").contains("\"00:00:00\""))
            // Un telefono in un altro fuso legge gli stessi istanti e scrive gli stessi byte.
            TimeZone.setDefault(TimeZone.getTimeZone("America/Los_Angeles")); assertEquals(5, b.giro().aggiunte)
            assertEquals(5, b.conta("AK102_ACTIVITY_SAMPLE"))
            assertEquals(scritti, scritti.keys.associateWith { b.file(it.removeSuffix(".jsonl")).readText() })
            assertEquals(0, a.giro().aggiunte)
        } finally { TimeZone.setDefault(prima) }
    }

    @Test fun secondiEMillisecondiNelloStessoGiorno() {
        val d = a.orologio(); a.misura(d, "2026-03-09T10:00:00Z", 1); a.ossigeno(d, "2026-03-09T10:00:00Z", 96); a.giro(); b.giro()
        assertEquals(ms("2026-03-09T10:00:00Z"), b.numero("SELECT TIMESTAMP FROM GENERIC_SPO2_SAMPLE"))
        assertEquals(ms("2026-03-09T10:00:00Z") / 1000, b.numero("SELECT TIMESTAMP FROM AK102_ACTIVITY_SAMPLE"))
    }

    @Test fun giorniVecchiSiRiscrivonoSoloSeCambiano() {
        val d = a.orologio(); for (m in 1..9) a.misura(d, "2025-0$m-01T10:00:00Z", m); assertEquals(9, a.giro().fileScritti)
        comune.modifiche.clear(); assertEquals(0, a.giro().fileScritti)
        a.misura(d, "2025-04-01T11:00:00Z", 1); a.giro()
        assertEquals(listOf("2025-04-01"), comune.modifiche.mapNotNull { Regex("""\d{4}-\d\d-\d\d""").find(it)?.value })
        // Una correzione vecchia senza righe nuove si vede al controllo completo.
        a.misura(d, "2025-05-01T10:00:00Z", 77); assertEquals(0, a.giro().fileScritti); assertEquals(1, a.giro(completo = true).fileScritti)
    }

    @Test fun nienteChiaviContattiMessaggi() {
        val d = riempi()
        a.metti("CONTACT", "DEVICE_ID" to d, "USER_ID" to 1, "CONTACT_ID" to "c", "NAME" to "SEGRETO", "NUMBER" to "SEGRETO")
        a.metti("REMINDER", "DEVICE_ID" to d, "USER_ID" to 1, "REMINDER_ID" to "r", "MESSAGE" to "SEGRETO", "DATE" to ms("2026-03-09T10:00:00Z"), "REPETITION" to 0)
        a.metti("DEVICE_ATTRIBUTES", "_id" to 1, "DEVICE_ID" to d, "FIRMWARE_VERSION1" to "SEGRETO", "VALID_FROM_UTC" to ms("2026-03-09T10:00:00Z"))
        a.db.execSQL("UPDATE USER SET NAME='SEGRETO'")
        a.giro(completo = true)
        assertTrue(tutti().isNotEmpty()); for (f in tutti()) assertFalse(f.name, f.readText().contains("SEGRETO"))
    }

    @Test fun unaTabellaOUnaColonnaSconosciutaNonArrivaAllSql() {
        riempi(); a.giro()
        val f = a.file("2026-03-09"); val r = f.readLines().dropLast(1).toMutableList()
        r += """{"tabella":"CONTACT","contenuto":"x","colonne":["ora","CONTACT_ID","NAME"]}"""; r += """["10:00:00","a","b"]"""
        r += """{"tabella":"GENERIC_SPO2_SAMPLE","contenuto":"x","colonne":["ora","TIMESTAMP","SPO2","X); DROP TABLE USER;--"]}"""; r += """["11:00:00",${ms("2026-03-09T11:00:00Z")},95,1]"""
        val corpo = (r.joinToString("\n") + "\n").toByteArray()
        f.writeBytes(corpo + "{\"fine\":true,\"righe\":27,\"sha256\":\"${it.ortix.smartwatch.sync.sha256(corpo)}\"}\n".toByteArray())
        b.giro()
        assertEquals(0, b.conta("CONTACT")); assertEquals(2, b.conta("GENERIC_SPO2_SAMPLE")); assertEquals(1, b.conta("USER"))
    }

    @Test fun nomiSicuriEDiversi() {
        assertEquals("AA-BB-CC-00-00-01", Nomi.sicuro(POLSO))
        assertTrue(Nomi.sicuro("../../x").let { '/' !in it && !it.startsWith(".") })
        assertTrue(Nomi.sicuro("a/b") != Nomi.sicuro("a?b"))
        assertNull(Nomi.giorno(".syncthing.2026-03-09.jsonl.tmp")); assertEquals("2026-03-09", Nomi.giorno("2026-03-09.sync-conflict-20260310-101112-ABCDEFG.jsonl"))
    }
}
