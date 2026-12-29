/*  Copyright (C) 2026 Alan Bimbati

    This file is part of Ortix Smartwatch, a modified version of Gadgetbridge.

    Ortix Smartwatch is free software: you can redistribute it and/or modify
    it under the terms of the GNU Affero General Public License as published
    by the Free Software Foundation, either version 3 of the License, or
    (at your option) any later version. It comes WITHOUT ANY WARRANTY.
    See <https://www.gnu.org/licenses/>. */
package it.ortix.smartwatch.ui

import android.content.Context
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.core.view.setPadding
import com.google.android.material.R as Mat
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import com.google.android.material.textview.MaterialTextView

/** Pochi mattoni, uguali per tutte le schermate Ortix. */
internal class Mattoni(private val c: Context) {
    fun dp(v: Int) = (v * c.resources.displayMetrics.density).toInt()
    fun colore(attr: Int) = MaterialColors.getColor(c, attr, 0)
    val tenue get() = colore(Mat.attr.colorOnSurfaceVariant)
    val forte get() = colore(Mat.attr.colorOnSurface)
    val verde get() = colore(androidx.appcompat.R.attr.colorPrimary)
    val errore get() = colore(androidx.appcompat.R.attr.colorError)

    fun colonna(p: Int = 0) = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(p)); layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT) }
    fun riga() = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT) }

    /** Una scheda. Restituisce la colonna da riempire. */
    fun LinearLayout.scheda(tocco: (() -> Unit)? = null, riempi: LinearLayout.() -> Unit) {
        val card = MaterialCardView(c).apply {
            radius = dp(20).toFloat(); cardElevation = 0f; strokeWidth = 0
            setCardBackgroundColor(colore(Mat.attr.colorSurfaceContainer))
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(12) }
            if (tocco != null) setOnClickListener { tocco() }
        }
        card.addView(colonna(16).apply(riempi)); addView(card)
    }

    fun testo(t: CharSequence, sp: Float = 14f, tinta: Int = tenue, grassetto: Boolean = false, sopra: Int = 0) = MaterialTextView(c).apply {
        text = t; textSize = sp; setTextColor(tinta)
        if (grassetto) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(sopra) }
    }
    fun LinearLayout.titolo(t: CharSequence) = testo(t, 17f, forte, true).also { it.isAccessibilityHeading(); addView(it) }
    fun LinearLayout.nota(t: CharSequence, tinta: Int = tenue, sopra: Int = 6) = testo(t, 14f, tinta, sopra = sopra).also(::addView)
    private fun TextView.isAccessibilityHeading() = androidx.core.view.ViewCompat.setAccessibilityHeading(this, true)

    fun icona(@DrawableRes d: Int, tinta: Int = tenue, lato: Int = 24) = ImageView(c).apply {
        setImageResource(d); setColorFilter(tinta); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        layoutParams = LinearLayout.LayoutParams(dp(lato), dp(lato)).apply { marginEnd = dp(12) }
    }

    fun bottone(t: String, pieno: Boolean = false, fai: () -> Unit) = MaterialButton(c, null, if (pieno) Mat.attr.materialButtonStyle else Mat.attr.materialButtonOutlinedStyle).apply {
        text = t; isAllCaps = false; setOnClickListener { fai() }
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(4) }
    }
}
