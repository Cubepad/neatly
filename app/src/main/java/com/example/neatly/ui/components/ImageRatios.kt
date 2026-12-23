package com.example.neatly.ui.components

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.mutableStateMapOf

/**
 * The shape (width ÷ height) of each photo once it has been shown, so note cards can size
 * themselves to fit the picture. Photos never change shape, so this is remembered between
 * launches: cards are the right height straight away instead of jumping once photos load.
 */
object ImageRatios {
    private val ratios = mutableStateMapOf<String, Float>()
    @Volatile private var prefs: SharedPreferences? = null

    fun load(context: Context) {
        kotlin.concurrent.thread(name = "image-ratios") {
            val p = context.getSharedPreferences("neatly_ratios", Context.MODE_PRIVATE)
            p.all.forEach { (name, r) -> if (r is Float && name !in ratios) ratios[name] = r }
            prefs = p
        }
    }

    fun get(name: String): Float? = ratios[name]

    fun put(name: String, ratio: Float) {
        if (ratios[name] == ratio) return
        ratios[name] = ratio
        prefs?.edit()?.putFloat(name, ratio)?.apply()
    }

    /** Forgets photos that no longer exist. */
    fun keepOnly(used: Set<String>) {
        val p = prefs ?: return
        val gone = p.all.keys - used
        if (gone.isNotEmpty()) p.edit().apply { gone.forEach { remove(it) } }.apply()
    }
}
