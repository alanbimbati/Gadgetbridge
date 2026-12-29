/*  Copyright (C) 2026 Alan Bimbati

    This file is part of Ortix Smartwatch, a modified version of Gadgetbridge.

    Ortix Smartwatch is free software: you can redistribute it and/or modify
    it under the terms of the GNU Affero General Public License as published
    by the Free Software Foundation, either version 3 of the License, or
    (at your option) any later version. It comes WITHOUT ANY WARRANTY.
    See <https://www.gnu.org/licenses/>. */
package it.ortix.smartwatch

import it.ortix.smartwatch.sync.*
import nodomain.freeyourgadget.gadgetbridge.test.TestBase
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.ConnectException
import java.net.InetAddress
import java.net.ServerSocket
import java.time.Instant
import java.util.Collections
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread

/** Un Syncthing finto su 127.0.0.1, con le risposte che dà quello vero. */
class SyncthingTest : TestBase() {
    private val presa = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val chieste = Collections.synchronizedList(ArrayList<String>())
    private var versione = "v2.2.0"
    private var tipo = "sendreceive"; private var pausa = false; private var soloIo = false
    private var connesso = true; private var remoto = "valid"; private var mancano = 0
    private var ha = true; private var cartella = "/storage/emulated/0/Sync"; private var conosce = true
    private val quando = System.currentTimeMillis() - 600_000
    private val recente = Recente("dati/t/o/2026/2026-03-09.jsonl", 123, quando)
    private val percorso = "/storage/emulated/0/Sync/Orologio"
    private fun link(k: String = "chiave-buona") = StLink(false, presa.localPort, null, k)
    private fun vista(l: StLink? = link(), segnali: Segnali = Segnali(segnale = true), r: List<Recente> = listOf(recente), p: String? = percorso) = Syncthing.controlla(segnali, p, r, l)

    private fun risposta(via: String): String? = when (via.substringBefore('?').removePrefix("/rest/")) {
        "noauth/health" -> """{"status":"OK"}"""
        "system/status" -> """{"myID":"IO"}"""
        "system/version" -> """{"version":"$versione"}"""
        "config/folders" -> """[{"id":"altra","path":"/storage/emulated/0/Altro","devices":[]},{"id":"abc","path":"$cartella","type":"$tipo","paused":$pausa,"devices":[{"deviceID":"IO"}${if (soloIo) "" else ",{\"deviceID\":\"PC\"}"}]}]"""
        "config/devices" -> """[{"deviceID":"IO","name":"Telefono"},{"deviceID":"PC","name":"Computer"}]"""
        "system/connections" -> """{"connections":{"PC":{"connected":$connesso}}}"""
        "db/status" -> """{"state":"idle","needTotalItems":0}"""
        "db/completion" -> """{"needItems":$mancano,"needDeletes":0,"remoteState":"$remoto"}"""
        "db/file" -> if (!conosce) null else { val v = """"version":["IO:3"]"""
            """{"local":{"size":123,"modified":"${Instant.ofEpochMilli(quando)}",$v},"global":{$v},"availability":[${if (ha) "{\"id\":\"PC\",\"fromTemporary\":false}" else ""}]}""" }
        else -> null
    }

    @Before fun avvia() {
        thread(isDaemon = true) { while (!presa.isClosed) runCatching { presa.accept().use { s ->
            val i = s.getInputStream().bufferedReader(); val prima = i.readLine() ?: return@use
            val testate = generateSequence { i.readLine()?.ifEmpty { null } }.toList(); val via = prima.split(' ')[1]
            chieste += "$prima ${testate.filter { it.startsWith("X-API-Key", true) }}"
            val aperta = "noauth" in via || testate.any { it.equals("X-API-Key: chiave-buona", true) }
            val corpo = if (aperta) risposta(via) else null
            val b = (corpo ?: "no").toByteArray()
            s.getOutputStream().run { write("HTTP/1.1 ${if (!aperta) "403 Forbidden" else if (corpo == null) "404 Not Found" else "200 OK"}\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n".toByteArray()); write(b); flush() }
        } } }
    }
    @After fun ferma() = presa.close()

    @Test fun senzaChiaveNonUsaLaReteENonPromette() {
        vista(null).let { assertEquals(StStato.COLLEGATA, it.stato); assertFalse(it.confermato) }
        assertEquals(StStato.NESSUNO, vista(null, Segnali()).stato); assertTrue(chieste.isEmpty())
    }

    @Test fun aggiornataSoloConConfermaDa22() {
        vista().let { assertEquals(StStato.AGGIORNATA, it.stato); assertEquals("Aggiornata su Computer", it.titolo); assertNotNull(it.avviso) }
        assertTrue(chieste.any { "db/file" in it && "Orologio%2Fdati%2Ft" in it }); assertTrue(chieste.all { it.startsWith("GET ") })
        for (v in listOf("v2.1.9", "v1.30.0", "boh", "")) { versione = v; vista().let { assertEquals(v, StStato.FORSE, it.stato); assertTrue(it.titolo.contains("da controllare")); assertNotNull(it.avviso) } }
        for (v in listOf("v2.2.0-rc.1", "v2.10.0", "v3.0.0")) { versione = v; assertEquals(v, StStato.AGGIORNATA, vista().stato) }
    }

    @Test fun maiAggiornataSenzaProva() {
        ha = false; assertEquals(StStato.COLLEGATA, vista().stato); ha = true
        conosce = false; assertEquals(StStato.COLLEGATA, vista().stato); conosce = true
        assertEquals(StStato.COLLEGATA, vista(r = emptyList()).stato)
        assertEquals("il file sul disco è diverso da quello che Syncthing conosce", StStato.COLLEGATA, vista(r = listOf(Recente(recente.percorso, 124, quando))).stato)
        assertEquals(StStato.IN_CORSO, vista(r = listOf(Recente(recente.percorso, 123, System.currentTimeMillis()))).stato)
        mancano = 2; assertEquals(StStato.IN_CORSO, vista().stato); mancano = 0
        remoto = "notSharing"; ha = false; assertTrue(vista().dettagli.any { "non ha ancora accettato" in it })
        pausa = true; assertTrue(vista().dettagli.single().contains("in pausa")); pausa = false
        soloIo = true; assertTrue(vista().dettagli.single().contains("nessun altro")); soloIo = false
        cartella = "/storage/emulated/0/Orolo"; assertEquals(StStato.NESSUNO, vista().stato)
    }

    @Test fun chiaveSbagliataESyncthingSpento() {
        vista(link("chiave-vecchia")).let { assertTrue(it.chiaveDaRifare); assertEquals(StStato.COLLEGATA, it.stato) }
        val l = link(); presa.close(); assertEquals(StStato.SPENTO, vista(l).stato)
        assertThrows(ConnectException::class.java) { StClient.link(l.port, "chiave-buona") }
    }

    @Test fun ilCollegamentoProvaLaChiave() {
        assertEquals("chiave-buona", StClient.link(presa.localPort, "chiave-buona").key)
        assertTrue("prima si guarda chi risponde, senza chiave", chieste.first().endsWith("[]"))
        assertThrows(WrongKey::class.java) { StClient.link(presa.localPort, "chiave-cattiva") }
    }

    @Test fun segnaleNelleCartelleSuperiori() {
        val r = File(app.cacheDir, "st"); File(r, "a/b/c").mkdirs()
        assertFalse(Segnali.sopra(File(r, "a/b/c"), r)); File(r, "a/.stfolder").mkdirs(); assertTrue(Segnali.sopra(File(r, "a/b/c"), r)); assertFalse(Segnali.sopra(File(r, "a/b/c"), File(r, "a/b")))
        assertEquals("abc", Segnali.idCartella("# x\nfolderID: abc\n"))
    }

    @Test fun chiaveDaEsportazione() {
        val xml = "<configuration><folder><apikey>no-no-no-no</apikey></folder><gui enabled=\"true\"><apikey>AbCdEf123456</apikey></gui></configuration>"
        assertEquals("AbCdEf123456", Syncthing.keyFromExport(ByteArrayInputStream(xml.toByteArray())))
        val zip = ByteArrayOutputStream().also { o -> ZipOutputStream(o).use { z -> z.putNextEntry(ZipEntry("key.pem")); z.write(1); z.putNextEntry(ZipEntry("config.xml")); z.write(xml.toByteArray()) } }.toByteArray()
        assertEquals("AbCdEf123456", Syncthing.keyFromExport(ByteArrayInputStream(zip))); assertNull(Syncthing.keyFromExport(ByteArrayInputStream("ciao".toByteArray())))
        assertNull(Syncthing.cleanKey("due parole qui")); assertEquals("AbCdEf123456", Syncthing.cleanKey(" AbCdEf123456\n"))
    }
}
