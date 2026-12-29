/*  Copyright (C) 2026 Alan Bimbati

    This file is part of Ortix Smartwatch, a modified version of Gadgetbridge.

    Ortix Smartwatch is free software: you can redistribute it and/or modify
    it under the terms of the GNU Affero General Public License as published
    by the Free Software Foundation, either version 3 of the License, or
    (at your option) any later version. It comes WITHOUT ANY WARRANTY.
    See <https://www.gnu.org/licenses/>. */
package it.ortix.smartwatch

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.edit
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import it.ortix.smartwatch.sync.Sincro
import it.ortix.smartwatch.sync.SyncWorker
import nodomain.freeyourgadget.gadgetbridge.BuildConfig
import nodomain.freeyourgadget.gadgetbridge.GBApplication

/** I punti in cui Ortix Smartwatch si aggancia a Gadgetbridge. Vale solo per il sapore `astro`. */
object OrtixApp {
    const val ATTIVA = BuildConfig.FLAVOR == "astro"
    @Suppress("KotlinConstantConditions")
    @JvmField val SCHEDE: List<String> = if (ATTIVA) listOf("oggi", "dashboard", "workouts", "devices") else listOf("dashboard", "workouts", "devices")
    @Suppress("KotlinConstantConditions")
    @JvmField val PRIMA: String = if (ATTIVA) "oggi" else "dashboard"

    @JvmStatic fun avvia(context: Context) {
        if (!ATTIVA) return
        mostraOggi()
        Thread { runCatching { Sincro(context).pulisci() } }.start()
        SyncWorker.programma(context)
        LocalBroadcastManager.getInstance(context).registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) { if (!i.getBooleanExtra(Sincro.NOSTRO, false)) SyncWorker.presto(context) }
        }, IntentFilter(GBApplication.ACTION_NEW_DATA))
    }

    /** Chi aveva già scelto le schede vede «Oggi» davanti alle sue. Una volta sola: poi decide chi usa l'app. */
    private fun mostraOggi() {
        val p = GBApplication.getPrefs().preferences
        if (p.getBoolean("ortix_oggi", false)) return
        p.edit {
            putBoolean("ortix_oggi", true)
            p.getString("main_screens", null)?.let { s -> if ("oggi" !in s.split(',')) putString("main_screens", "oggi,$s") }
            putString("default_main_screen", "oggi")
            if (!p.contains("pref_key_accent_color")) putString("pref_key_accent_color", "green")
        }
    }
}
