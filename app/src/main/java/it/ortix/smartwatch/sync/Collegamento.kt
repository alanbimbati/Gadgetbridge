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

/**
 * Da dove arrivano la cartella e lo stato di Syncthing. Il resto dell'app passa solo di qui: quando Ortix File
 * offrirà cartella, stato e conflitti alle altre app Ortix, basterà un'altra realizzazione di questa interfaccia.
 */
interface Collegamento {
    /** La cartella, già controllata. Lancia [CartellaPersa] se non è raggiungibile. */
    fun cartella(): Cartella
    /** Il percorso da mostrare e da dare a Syncthing, se si conosce. */
    val percorso: String?
    fun segnali(): Segnali
    /** Lo stato, controllato sui file che questo telefono ha scritto per ultimi. */
    fun stato(recenti: List<Recente>): StVista
}

/** Cartella scelta con il selettore di Android; stato chiesto direttamente a Syncthing, se c'è la chiave. */
class CollegamentoDiretto(context: Context, albero: Uri, private val link: () -> StLink?) : Collegamento {
    private val saf = CartellaSaf(context, albero)
    override fun cartella(): Cartella = saf.also { it.controlla() }
    override val percorso get() = saf.percorso
    override fun segnali() = saf.segnali()
    override fun stato(recenti: List<Recente>) = Syncthing.controlla(segnali(), percorso, recenti, link())
}
