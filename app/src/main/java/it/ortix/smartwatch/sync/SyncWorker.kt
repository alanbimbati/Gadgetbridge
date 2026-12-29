/*  Copyright (C) 2026 Alan Bimbati

    This file is part of Ortix Smartwatch, a modified version of Gadgetbridge.

    Ortix Smartwatch is free software: you can redistribute it and/or modify
    it under the terms of the GNU Affero General Public License as published
    by the Free Software Foundation, either version 3 of the License, or
    (at your option) any later version. It comes WITHOUT ANY WARRANTY.
    See <https://www.gnu.org/licenses/>. */
package it.ortix.smartwatch.sync

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.PeriodicWorkRequest
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/** Ogni sei ore, e poco dopo che l'orologio ha mandato dati nuovi. Se si ferma a metà, riprende dal punto in cui era. */
class SyncWorker(context: Context, parametri: WorkerParameters) : Worker(context, parametri) {
    override fun doWork(): Result {
        val s = Sincro(applicationContext)
        if (!s.accesa) return Result.success()
        return try {
            val e = s.esegui(fermati = ::isStopped)
            if (s.copiaScaduta() && !isStopped) runCatching { s.copia(::isStopped) }
            if (e.interrotto) Result.retry() else Result.success()
        } catch (_: CartellaPersa) { Result.failure() } catch (_: Exception) { if (runAttemptCount < 3) Result.retry() else Result.failure() }
    }

    companion object {
        private const val PERIODICO = "ortix-sync"
        private const val PRESTO = "ortix-sync-presto"
        private val vincoli = Constraints.Builder().setRequiresBatteryNotLow(true).build()

        fun programma(context: Context) {
            val w = WorkManager.getInstance(context)
            if (Sincro(context).accesa) w.enqueueUniquePeriodicWork(PERIODICO, ExistingPeriodicWorkPolicy.KEEP, PeriodicWorkRequest.Builder(SyncWorker::class.java, 6, TimeUnit.HOURS).setConstraints(vincoli).build())
            else { w.cancelUniqueWork(PERIODICO); w.cancelUniqueWork(PRESTO) }
        }

        /** I dati arrivano a gruppi: si aspettano dieci minuti e si scrive una volta sola. */
        fun presto(context: Context) {
            if (!Sincro(context).accesa) return
            WorkManager.getInstance(context).enqueueUniqueWork(PRESTO, ExistingWorkPolicy.KEEP, OneTimeWorkRequest.Builder(SyncWorker::class.java).setConstraints(vincoli).setInitialDelay(10, TimeUnit.MINUTES).build())
        }
    }
}
