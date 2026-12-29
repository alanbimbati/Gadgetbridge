/*  Copyright (C) 2026 Alan Bimbati

    This file is part of Ortix Smartwatch, a modified version of Gadgetbridge.

    Ortix Smartwatch is free software: you can redistribute it and/or modify
    it under the terms of the GNU Affero General Public License as published
    by the Free Software Foundation, either version 3 of the License, or
    (at your option) any later version. It comes WITHOUT ANY WARRANTY.
    See <https://www.gnu.org/licenses/>. */
package it.ortix.smartwatch.sync

import android.database.sqlite.SQLiteDatabase

class Colonna(val nome: String, val obbligatoria: Boolean, val tipo: String)

/** Una tabella che può entrare nei file aperti, con lo schema che ha su questo telefono. */
class Tabella(
    val nome: String,
    val gruppo: String,
    /** Colonna dell'istante. Null per i dettagli, che stanno nel giorno del loro padre. */
    val istante: String?,
    val colonne: List<Colonna>,
    val ordine: List<String>,
    val numerata: Numerata? = null,
    val padre: String? = null,
) {
    val nomiColonne = colonne.map { it.nome }
}

/** Righe con un numero progressivo diverso su ogni telefono: si riconoscono da [chiave]. */
class Numerata(val id: String, val chiave: List<String>, val dettagli: List<String> = emptyList())

/**
 * Che cosa può uscire dal telefono in chiaro. Vale ciò che è elencato qui: il resto non esce, e
 * TabelleTest fallisce se Gadgetbridge aggiunge una tabella che nessuno ha ancora guardato.
 */
object Tabelle {
    private val NUMERATE = mapOf(
        "BASE_ACTIVITY_SUMMARY" to Numerata("_id", listOf("START_TIME")),
        "HUAWEI_WORKOUT_SUMMARY_SAMPLE" to Numerata("WORKOUT_ID", listOf("START_TIMESTAMP", "WORKOUT_NUMBER"), listOf(
            "HUAWEI_WORKOUT_DATA_SAMPLE", "HUAWEI_WORKOUT_PACE_SAMPLE", "HUAWEI_WORKOUT_SECTIONS_SAMPLE", "HUAWEI_WORKOUT_SP_O2_SAMPLE",
            "HUAWEI_WORKOUT_SUMMARY_ADDITIONAL_VALUES_SAMPLE", "HUAWEI_WORKOUT_SWIM_SEGMENTS_SAMPLE")),
        "HUAWEI_DICT_DATA" to Numerata("DICT_ID", listOf("START_TIMESTAMP", "DICT_CLASS"), listOf("HUAWEI_DICT_DATA_VALUES")),
        "HUAWEI_ECG_SUMMARY_SAMPLE" to Numerata("ECG_ID", listOf("START_TIMESTAMP"), listOf("HUAWEI_ECG_DATA_SAMPLE")),
        "GARMIN_ECG_SUMMARY_SAMPLE" to Numerata("ECG_ID", listOf("START_TIMESTAMP"), listOf("GARMIN_ECG_DATA_SAMPLE")),
        "WITHINGS_ECG_SUMMARY_SAMPLE" to Numerata("ECG_ID", listOf("START_TIMESTAMP"), listOf("WITHINGS_ECG_DATA_SAMPLE")),
        "XIAOMI_HIPEE_P1_READING" to Numerata("_id", listOf("TIMESTAMP", "RECORD_TYPE", "STARTUP_TIME")),
    )
    private val DETTAGLI = NUMERATE.flatMap { (p, n) -> n.dettagli.map { it to p } }.toMap()

    /** Tabelle legate a un orologio che restano fuori, e perché. */
    val ESCLUSE = mapOf(
        "ALARM" to "sveglie", "REMINDER" to "promemoria", "CONTACT" to "contatti", "WORLD_CLOCK" to "impostazioni",
        "CALENDAR_SYNC_STATE" to "calendario", "APP_SPECIFIC_NOTIFICATION_SETTING" to "notifiche", "INTERNET_FIREWALL_RULE" to "impostazioni di rete",
        "AUDIO_RECORDING" to "registrazioni audio", "DEVICE_MUSIC_FILE" to "musica", "PENDING_FILE" to "indice interno",
        "DEVICE_ATTRIBUTES" to "indice interno", "GARMIN_FIT_FILE" to "file originali, solo nella copia completa", "XIAOMI_ACTIVITY_FILE" to "indice interno",
        "HEALTH_CONNECT_SLEEP_SESSION" to "indice interno", "HEALTH_CONNECT_SYNC_STATE" to "indice interno",
        "HEALTH_CONNECT_WORKOUT_SYNC_FAILURE" to "indice interno", "WORKOUT_UPLOAD" to "servizi esterni",
        "WORKOUT_TEMPLATE" to "impostazioni", "WORKOUT_TEMPLATE_STEP" to "impostazioni", "USER" to "profilo", "USER_ATTRIBUTES" to "profilo",
    )

    /** Percorsi di file su questo telefono: nei file aperti diventano allegati. */
    val PERCORSI = setOf("GPX_TRACK", "RAW_DETAILS_PATH", "GPX_FILE_LOCATION", "RAW_GPS_FILE_LOCATION")
    private val MAI = setOf("DEVICE_ID", "USER_ID", "HEADER_PHOTO")

    fun ammessa(nome: String) = nome !in ESCLUSE &&
        (nome in NUMERATE || nome in DETTAGLI || nome == "BATTERY_LEVEL" || nome.endsWith("_SAMPLE") || nome.endsWith("_ACTIVITY_OVERLAY"))

    fun gruppo(nome: String) = when {
        nome == "BASE_ACTIVITY_SUMMARY" || "WORKOUT" in nome || "SPORT" in nome -> "allenamenti"
        "SLEEP" in nome || "NAP" in nome -> "sonno"
        "HEART" in nome || "PULSE" in nome || "HRV" in nome || "_RR_" in nome || "ECG" in nome -> "cuore"
        "SPO2" in nome -> "ossigeno"
        "BATTERY" in nome || "SOLAR" in nome -> "batteria"
        "ACTIVITY" in nome || "STEPS" in nome || "DAILY" in nome -> "passi, battito e attività"
        else -> "altre misure"
    }

    /** Lo schema viene dal database: una colonna nuova entra da sola, una sconosciuta non arriva mai all'SQL. */
    fun catalogo(db: SQLiteDatabase): Map<String, Tabella> {
        val nomi = db.rawQuery("SELECT name FROM sqlite_master WHERE type='table' ORDER BY name", null).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
        return nomi.filter(::ammessa).mapNotNull { nome ->
            val colonne = ArrayList<Colonna>(); val chiave = ArrayList<Pair<Int, String>>()
            db.rawQuery("PRAGMA table_info(\"$nome\")", null).use { c ->
                while (c.moveToNext()) {
                    colonne += Colonna(c.getString(1), c.getInt(3) != 0 && c.isNull(4), c.getString(2))
                    if (c.getInt(5) > 0) chiave += c.getInt(5) to c.getString(1)
                }
            }
            val presenti = colonne.map { it.nome }
            val numerata = NUMERATE[nome]; val padre = DETTAGLI[nome]
            val togli = MAI + listOfNotNull(numerata?.id, padre?.let { NUMERATE.getValue(it).id })
            val ordine = chiave.sortedBy { it.first }.map { it.second }
            val istante = when {
                padre != null -> null
                numerata != null -> numerata.chiave.first()
                "TIMESTAMP" in ordine -> "TIMESTAMP"
                "TIMESTAMP_FROM" in ordine -> "TIMESTAMP_FROM"
                else -> return@mapNotNull null
            }
            if (padre == null && "DEVICE_ID" !in presenti) return@mapNotNull null
            Tabella(nome, gruppo(nome), istante, colonne.filter { it.nome !in togli }, if (numerata != null) numerata.chiave + numerata.id else ordine, numerata, padre)
        }.associateBy { it.nome }
    }

    fun idDelPadre(t: Tabella) = NUMERATE.getValue(t.padre!!).id
}
