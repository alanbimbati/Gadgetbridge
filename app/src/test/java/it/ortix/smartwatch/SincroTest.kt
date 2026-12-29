/*  Copyright (C) 2026 Alan Bimbati

    This file is part of Ortix Smartwatch, a modified version of Gadgetbridge.

    Ortix Smartwatch is free software: you can redistribute it and/or modify
    it under the terms of the GNU Affero General Public License as published
    by the Free Software Foundation, either version 3 of the License, or
    (at your option) any later version. It comes WITHOUT ANY WARRANTY.
    See <https://www.gnu.org/licenses/>. */
package it.ortix.smartwatch

import it.ortix.smartwatch.sync.*
import nodomain.freeyourgadget.gadgetbridge.BuildConfig
import nodomain.freeyourgadget.gadgetbridge.GBApplication
import nodomain.freeyourgadget.gadgetbridge.R
import nodomain.freeyourgadget.gadgetbridge.database.DBHelper
import nodomain.freeyourgadget.gadgetbridge.impl.GBDevice
import nodomain.freeyourgadget.gadgetbridge.model.DeviceType
import nodomain.freeyourgadget.gadgetbridge.test.TestBase
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import javax.crypto.spec.SecretKeySpec
import kotlin.random.Random

class TabelleTest : TestBase() {
    /** Una tabella nuova di Gadgetbridge fa fallire questo test finché qualcuno non decide se può uscire in chiaro. */
    @Test fun ogniTabellaDiUnOrologioEStataGuardata() {
        val db = GBApplication.acquireDB().use { it.database }
        val nomi = db.rawQuery("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' AND name NOT LIKE 'android_%'", null).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
        val catalogo = Tabelle.catalogo(db)
        val altre = setOf("DEVICE", "TAG", "ACTIVITY_DESCRIPTION", "ACTIVITY_DESC_TAG_LINK",
            // Impostazioni dell'app, non dell'orologio: non hanno né istante né orologio, quindi non possono uscire.
            "PEBBLE_APPSTORE_ID_ENTRY", "NOTIFICATION_FILTER", "NOTIFICATION_FILTER_ENTRY", "NOTIFICATION_APP_CONFIG_ENTRY", "NOTIFICATION_APP_FILTER_ENTRY", "NOTIFICATION_APP_REPLACEMENT_ENTRY")
        assertEquals(emptyList<String>(), altre.filter { it in catalogo })
        assertEquals(emptyList<String>(), nomi.filter { it !in catalogo && it !in Tabelle.ESCLUSE && it !in altre })
        assertEquals(emptyList<String>(), Tabelle.ESCLUSE.keys.filter { it in catalogo })
        assertTrue(catalogo.size.toString(), catalogo.size > 50)
        // Ogni tabella con un numero progressivo deve avere una chiave naturale.
        for (t in catalogo.values) if (t.padre == null) assertNotNull(t.nome, t.istante) else assertTrue(t.padre in catalogo)
        for (t in catalogo.values.filter { it.numerata == null }) db.rawQuery("PRAGMA table_info(${t.nome})", null).use { c -> while (c.moveToNext()) if (c.getString(1) == "_id") fail("${t.nome} ha un numero progressivo") }
        val vietate = Regex("TOKEN|PASSWORD|SECRET|AUTH|CONTACT|PHONE|MESSAGE|HEADER_PHOTO")
        for (t in catalogo.values) assertTrue(t.nome, t.nomiColonne.none { it != "GROUND_CONTACT_TIME" && vietate.containsMatchIn(it) }) // tempo di appoggio del piede nella corsa
    }
}

class CifraTest : TestBase() {
    @get:Rule val temp = TemporaryFolder()
    private val k = Cifra.chiave("password di prova", giri = 1000)
    private fun chiudi(b: ByteArray) = ByteArrayOutputStream().also { Cifra.chiudi(k, ByteArrayInputStream(b), it) }.toByteArray()
    private fun apri(b: ByteArray, p: String = "password di prova") = ByteArrayOutputStream().also { Cifra.apri(p, ByteArrayInputStream(b), it) }.toByteArray()

    @Test fun andataERitorno() { for (n in listOf(0, 1, (1 shl 20) - 1, 1 shl 20, (1 shl 20) + 1, 3 shl 20)) { val b = Random(n).nextBytes(n); assertArrayEquals("$n", b, apri(chiudi(b))) } }

    @Test fun vettoreNotoDiPbkdf2() = assertEquals("c5e478d59288c841aa530db6845c4c8d962893a001ce4e11a4963873aa98134a", Cifra.chiave("password", "salt".toByteArray(), 4096).k.esadecimale())

    @Test fun passwordSbagliataEFileRovinati() {
        val c = chiudi(Random(1).nextBytes((2 shl 20) + 500)); val testa = 60; val pezzo = (1 shl 20) + 16
        assertThrows(PasswordSbagliata::class.java) { apri(c, "un'altra password") }
        assertThrows(IOException::class.java) { apri(c.copyOf(testa + pezzo)) }
        assertThrows(IOException::class.java) { apri(c.copyOf(testa + 2 * pezzo)) }
        assertThrows(IOException::class.java) { apri(c.copyOf(c.size - 1)) }
        assertThrows(IOException::class.java) { apri(c + 0) }
        assertThrows(IOException::class.java) { apri(c.copyOf(20)) }
        assertThrows(IOException::class.java) { apri(c.copyOf().also { it[30] = (it[30] + 1).toByte() }) }
        assertThrows(IOException::class.java) { apri(c.copyOfRange(0, testa) + c.copyOfRange(testa + pezzo, testa + 2 * pezzo) + c.copyOfRange(testa, testa + pezzo) + c.copyOfRange(testa + 2 * pezzo, c.size)) }
        assertFalse("due copie uguali non si somigliano", chiudi(ByteArray(100)).contentEquals(chiudi(ByteArray(100))))
    }

    /** Lo stesso file si apre senza l'app. */
    @Test fun siApreConPython() {
        val py = System.getenv("ORTIX_PYTHON") ?: "python3"
        assumeTrue(runCatching { ProcessBuilder(py, "-c", "import cryptography").start().waitFor() == 0 }.getOrDefault(false))
        val b = Random(5).nextBytes((1 shl 20) + 77)
        val da = temp.newFile("c.ortixcopia").apply { writeBytes(chiudi(b)) }; val a = File(temp.root, "c.zip")
        val script = File("../tools/ortix/apri_copia.py").takeIf { it.isFile } ?: File("tools/ortix/apri_copia.py")
        val p = ProcessBuilder(py, script.path, da.path, a.path).redirectErrorStream(true).apply { environment()["ORTIX_PASSWORD"] = "password di prova" }.start()
        val uscita = p.inputStream.bufferedReader().readText(); assertTrue(p.waitFor(60, TimeUnit.SECONDS))
        assertEquals(uscita, 0, p.exitValue()); assertArrayEquals(b, a.readBytes())
    }

    @Test fun iSegretiRestanoCifratiEFuoriDaiSalvataggi() {
        val s = Segreti(app) { SecretKeySpec(ByteArray(32) { 7 }, "AES") }
        s.salvaSyncthing(StLink(true, 8384, "aa", "chiave-molto-segreta"))
        assertEquals("chiave-molto-segreta", s.syncthing()!!.key)
        assertFalse(s.syncthing().toString().contains("segreta"))
        val scritto = app.getSharedPreferences("ortix_segreti", 0).all.toString()
        assertFalse(scritto.contains("segreta"))
        assertNull(Segreti(app) { SecretKeySpec(ByteArray(32) { 8 }, "AES") }.syncthing())
    }
}

class RiepilogoTest : TestBase() {
    @Test fun unaRigaPerGiornoDelTelefono() {
        val prima = TimeZone.getDefault(); TimeZone.setDefault(TimeZone.getTimeZone("Europe/Rome"))
        try {
            val dev = DBHelper.getDevice(GBDevice(POLSO, "Prova", null, null, DeviceType.AK102), daoSession); val u = DBHelper.getUser(daoSession)
            fun m(q: String, p: Int, b: Int) = dbHandler.database.execSQL("INSERT INTO AK102_ACTIVITY_SAMPLE (TIMESTAMP, DEVICE_ID, USER_ID, STEPS, DISTANCE_CM, ACTIVE_CALORIES, RAW_KIND, HEART_RATE) VALUES (${ms(q) / 1000}, ${dev.id}, ${u.id}, $p, 0, 0, 0, $b)")
            // Le 23:30 UTC del 9 sono già il 10 a Roma.
            m("2026-03-09T10:00:00Z", 100, 60); m("2026-03-09T11:00:00Z", 50, 80); m("2026-03-09T23:30:00Z", 7, 255)
            val g = java.time.LocalDate.parse("2026-03-09").toEpochDay()
            val o = Orologio(dev.id!!, POLSO, "Prova", "", null, "AK102", null, null)
            val t = Riepilogo(app)(o, setOf(g, g + 1), mapOf("riepilogo-2026.csv" to "data,x\n2026-01-01,5,,,,,0\n")).getValue("riepilogo-2026.csv").lines()
            assertEquals("data,passi,battito_minimo,battito_medio,battito_massimo,ossigeno_medio,minuti_di_sonno", t[0])
            assertEquals("2026-01-01,5,,,,,0", t[1])
            assertTrue(t[2], t[2].startsWith("2026-03-09,150,60,70,80,,")); assertTrue(t[3], t[3].startsWith("2026-03-10,7,,,,,"))
        } finally { TimeZone.setDefault(prima) }
    }
}

class MarchioTest : TestBase() {
    @Test fun ilNomeNonEPiuGadgetbridge() {
        assumeTrue(OrtixApp.ATTIVA)
        assertEquals("it.astrobridge.app", BuildConfig.APPLICATION_ID.removeSuffix(".nightly"))
        for (l in listOf("en", "it", "de", "fr", "ja", "ru", "ar", "pt-rBR", "zh-rCN")) {
            org.robolectric.RuntimeEnvironment.setQualifiers("+$l")
            val r = app.createConfigurationContext(app.resources.configuration)
            for (s in listOf(R.string.app_name, R.string.title_activity_controlcenter, R.string.about_activity_title, R.string.gadgetbridge_running, R.string.about_description, R.string.permission_notification_listener))
                assertFalse("$l: ${r.getString(s)}", r.getString(s).contains("Gadgetbridge"))
            // L'origine, invece, è dichiarata in ogni lingua.
            assertTrue(r.getString(R.string.ortix_origine_testo).let { "Gadgetbridge" in it && "AGPL-3.0" in it }); assertTrue("codeberg.org/Freeyourgadget/Gadgetbridge" in r.getString(R.string.ortix_sorgenti))
        }
    }

    @Test fun spentaFinoAllaScelta() {
        val s = Sincro(app)
        assertFalse(s.accesa); assertNull(s.cartella); assertFalse(s.copieAttive); assertFalse(s.copiaScaduta())
        assertEquals("oggi", OrtixApp.PRIMA)
        assertTrue(Regex(".+-[0-9a-f]{6}").matches(s.telefono)); assertEquals(s.telefono, Sincro(app).telefono)
    }
}
