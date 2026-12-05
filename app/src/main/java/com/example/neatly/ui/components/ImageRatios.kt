package com.example.neatly.ui.components

import androidx.compose.runtime.mutableStateMapOf

/**
 * The shape (width ÷ height) of each photo once it has been shown, so note cards can size
 * themselves to fit the picture. Kept for the life of the app; photos never change shape.
 */
object ImageRatios {
    private val ratios = mutableStateMapOf<String, Float>()
    fun get(name: String): Float? = ratios[name]
    fun put(name: String, ratio: Float) { if (ratios[name] != ratio) ratios[name] = ratio }
}
