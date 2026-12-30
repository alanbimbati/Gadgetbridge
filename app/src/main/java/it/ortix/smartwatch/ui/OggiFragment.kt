/*  Copyright (C) 2026 Alan Bimbati

    This file is part of Ortix Smartwatch, a modified version of Gadgetbridge.

    Ortix Smartwatch is free software: you can redistribute it and/or modify
    it under the terms of the GNU Affero General Public License as published
    by the Free Software Foundation, either version 3 of the License, or
    (at your option) any later version. It comes WITHOUT ANY WARRANTY.
    See <https://www.gnu.org/licenses/>. */
package it.ortix.smartwatch.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.core.view.setPadding
import androidx.core.widget.NestedScrollView
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import it.ortix.smartwatch.sync.Ortix
import it.ortix.smartwatch.sync.Sincro
import it.ortix.smartwatch.sync.StVista
import it.ortix.smartwatch.sync.VistaOrtix
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nodomain.freeyourgadget.gadgetbridge.GBApplication
import nodomain.freeyourgadget.gadgetbridge.R
import nodomain.freeyourgadget.gadgetbridge.activities.AboutActivity
import nodomain.freeyourgadget.gadgetbridge.activities.discovery.DiscoveryActivityV2
import nodomain.freeyourgadget.gadgetbridge.devices.fitcloud.ak102.Ak102Coordinator
import nodomain.freeyourgadget.gadgetbridge.devices.fitcloud.watchface.AstroFacesActivity
import nodomain.freeyourgadget.gadgetbridge.impl.GBDevice
import nodomain.freeyourgadget.gadgetbridge.model.DailyTotals
import java.text.NumberFormat
import java.util.Calendar

/** La prima schermata: l'orologio, i numeri di oggi, i quadranti e la sincronizzazione. */
class OggiFragment : Fragment() {
    private class Numeri(val passi: Long, val sonno: Long, val battito: Int?)

    private lateinit var m: Mattoni
    private lateinit var pagina: LinearLayout
    private val numeri = HashMap<String, Numeri>()
    private var vista: StVista? = null
    private var ortix: VistaOrtix? = null
    private var lettura: Job? = null

    private val ricevitore = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) { if (view != null) leggi() }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        m = Mattoni(requireContext()); pagina = m.colonna(16)
        return NestedScrollView(requireContext()).apply { addView(pagina); layoutParams = ViewGroup.LayoutParams(-1, -1) }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        disegna()
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                val b = LocalBroadcastManager.getInstance(requireContext())
                b.registerReceiver(ricevitore, IntentFilter(GBDevice.ACTION_DEVICE_CHANGED).apply { addAction(GBApplication.ACTION_NEW_DATA) })
                try { leggi(); kotlinx.coroutines.awaitCancellation() } finally { b.unregisterReceiver(ricevitore) }
            }
        }
    }

    private fun orologi() = GBApplication.app().deviceManager.devices

    /** Più avvisi vicini fanno una lettura sola. */
    private fun leggi() {
        disegna()
        lettura?.cancel()
        lettura = viewLifecycleOwner.lifecycleScope.launch {
            delay(300)
            val ctx = requireContext().applicationContext
            val (n, v, o) = withContext(Dispatchers.IO) {
                val s = Sincro(ctx); val conOrtix = s.accesa && s.conOrtix
                Triple(orologi().filter { it.deviceCoordinator.supportsActivityTracking(it) }.mapNotNull { d -> runCatching { d.address to oggi(d) }.getOrNull() }.toMap(),
                    if (conOrtix) null else runCatching { if (s.accesa) s.vista() else null }.getOrNull(),
                    if (conOrtix) Ortix.leggi(ctx) else null)
            }
            numeri.clear(); numeri.putAll(n); vista = v; ortix = o
            disegna()
        }
    }

    private fun oggi(d: GBDevice): Numeri = GBApplication.acquireDbReadOnly().use { h ->
        val t = DailyTotals.getDailyTotalsForDevice(d, Calendar.getInstance(), h)
        val inizio = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0) }.timeInMillis / 1000
        Numeri(t.steps, t.sleep, DailyTotals.getSamples(h, d, inizio.toInt(), (System.currentTimeMillis() / 1000).toInt()).lastOrNull { it.heartRate in 25..249 }?.heartRate)
    }

    private fun apri(c: Class<*>, d: GBDevice? = null) = startActivity(Intent(requireContext(), c).apply { if (d != null) putExtra(GBDevice.EXTRA_DEVICE, d) })

    private fun disegna() = with(m) {
        pagina.removeAllViews()
        val tutti = orologi()
        if (tutti.isEmpty()) pagina.scheda {
            titolo("Nessun orologio")
            nota("Aggiungi il tuo orologio: passi, battito e sonno restano su questo telefono.")
            addView(bottone("Aggiungi un orologio", true) { apri(DiscoveryActivityV2::class.java) })
        }
        for (d in tutti) orologio(d)
        sincronizzazione()
        pagina.addView(testo("Basata su Gadgetbridge, software libero AGPL-3.0", 13f).apply {
            gravity = android.view.Gravity.CENTER; minHeight = dp(48); setPadding(dp(8)); setOnClickListener { apri(AboutActivity::class.java) }
        })
    }

    private fun Mattoni.orologio(d: GBDevice) = pagina.scheda {
        addView(riga().apply {
            addView(icona(R.drawable.ic_watch, if (d.isConnected) verde else tenue, 32))
            addView(colonna().apply {
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                titolo(d.aliasOrName)
                val batteria = d.getBatteryLevel(0).takeIf { it in 0..100 }
                addView(testo(d.getStateString(requireContext()) + (batteria?.let { " · batteria $it%" } ?: "")))
            })
        })
        numeri[d.address]?.let { n ->
            addView(riga().apply {
                setPadding(0, dp(16), 0, dp(4))
                numero(R.drawable.ic_steps, NumberFormat.getIntegerInstance().format(n.passi.coerceAtLeast(0)), "passi oggi")
                numero(R.drawable.ic_heart, n.battito?.toString() ?: "–", "battito")
                numero(R.drawable.ic_activity_sleep, if (n.sonno > 0) "${n.sonno / 60}h ${n.sonno % 60}m" else "–", "sonno")
            })
        }
        if (!d.isConnected) addView(bottone(if (d.isConnecting) "Collegamento in corso…" else "Collega") { GBApplication.deviceService(d).connect() }.apply { isEnabled = !d.isConnecting })
        if (d.deviceCoordinator is Ak102Coordinator) addView(bottone("Quadranti") { apri(AstroFacesActivity::class.java, d) })
    }

    private fun LinearLayout.numero(icona: Int, valore: String, che: String) = addView(m.colonna().apply {
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        addView(m.icona(icona)); addView(m.testo(valore, 20f, m.forte, true, 4)); addView(m.testo(che, 13f))
        contentDescription = "$che: $valore"; isFocusable = true
    })

    private fun Mattoni.sincronizzazione() {
        val s = Sincro(requireContext())
        pagina.scheda({ apri(SincronizzazioneActivity::class.java) }) {
            titolo("Sincronizzazione")
            if (!s.accesa) nota("Spenta. Con Syncthing i dati dell'orologio arrivano sugli altri tuoi dispositivi, senza server.")
            else {
                val e = s.errore
                if (e != null) nota(e, errore)
                if (s.conOrtix) {
                    // La cartella è quella di Ortix: lo stato è il suo, con i titoli comuni alle app Ortix.
                    val o = ortix
                    if (o != null && !o.pronto) nota(o.titolo)
                    else addView(riga().apply {
                        setPadding(0, dp(8), 0, 0)
                        val (i, t) = SincronizzazioneActivity.aspettoOrtix(o, this@sincronizzazione)
                        addView(icona(i, t)); addView(testo(o?.titolo ?: "Controllo in corso…", 15f, t))
                    })
                } else {
                    addView(riga().apply {
                        setPadding(0, dp(8), 0, 0)
                        val (i, t) = SincronizzazioneActivity.aspettoSyncthing(vista, this@sincronizzazione)
                        addView(icona(i, t)); addView(testo(vista?.titolo ?: "Controllo in corso…", 15f, t))
                    })
                    vista?.avviso?.let { nota(it) }
                }
            }
        }
    }
}
