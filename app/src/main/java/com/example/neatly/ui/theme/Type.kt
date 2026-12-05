package com.example.neatly.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.example.neatly.R

/** Slightly condensed: the width axis runs 75–100, so 88 tightens it without feeling squashed. */
private const val BRICOLAGE_WIDTH = 88f

private fun bricolage(weight: FontWeight, opticalSize: Float) = Font(
    R.font.bricolage_grotesque,
    weight = weight,
    variationSettings = FontVariation.Settings(
        FontVariation.weight(weight.weight),
        FontVariation.width(BRICOLAGE_WIDTH),
        FontVariation.Setting("opsz", opticalSize),
    ),
)

/** Big, characterful cuts for display & headline sizes. */
val BricolageDisplay = FontFamily(
    bricolage(FontWeight.Medium, 72f),
    bricolage(FontWeight.SemiBold, 72f),
    bricolage(FontWeight.Bold, 72f),
    bricolage(FontWeight.ExtraBold, 72f),
)

/** Tighter optical size for titles, cards and app bars. */
val BricolageTitle = FontFamily(
    bricolage(FontWeight.Medium, 24f),
    bricolage(FontWeight.SemiBold, 24f),
    bricolage(FontWeight.Bold, 24f),
)

private fun figtree(weight: FontWeight, italic: Boolean = false) = Font(
    if (italic) R.font.figtree_italic else R.font.figtree,
    weight = weight,
    style = if (italic) FontStyle.Italic else FontStyle.Normal,
    variationSettings = FontVariation.Settings(FontVariation.weight(weight.weight)),
)

val Figtree = FontFamily(
    figtree(FontWeight.Normal), figtree(FontWeight.Normal, true),
    figtree(FontWeight.Medium), figtree(FontWeight.Medium, true),
    figtree(FontWeight.SemiBold), figtree(FontWeight.SemiBold, true),
    figtree(FontWeight.Bold), figtree(FontWeight.Bold, true),
    figtree(FontWeight.ExtraBold), figtree(FontWeight.ExtraBold, true),
)

private val base = Typography()

val Typography = Typography(
    displayLarge = base.displayLarge.copy(fontFamily = BricolageDisplay, fontWeight = FontWeight.Bold, letterSpacing = (-0.02).em),
    displayMedium = base.displayMedium.copy(fontFamily = BricolageDisplay, fontWeight = FontWeight.Bold, letterSpacing = (-0.02).em),
    displaySmall = base.displaySmall.copy(fontFamily = BricolageDisplay, fontWeight = FontWeight.Bold, letterSpacing = (-0.015).em),
    headlineLarge = base.headlineLarge.copy(fontFamily = BricolageDisplay, fontWeight = FontWeight.Bold, letterSpacing = (-0.01).em),
    headlineMedium = base.headlineMedium.copy(fontFamily = BricolageDisplay, fontWeight = FontWeight.Bold, letterSpacing = (-0.01).em),
    headlineSmall = base.headlineSmall.copy(fontFamily = BricolageTitle, fontWeight = FontWeight.Bold),
    titleLarge = base.titleLarge.copy(fontFamily = BricolageTitle, fontWeight = FontWeight.Bold),
    titleMedium = base.titleMedium.copy(fontFamily = BricolageTitle, fontWeight = FontWeight.SemiBold, fontSize = 17.sp, letterSpacing = 0.sp),
    titleSmall = base.titleSmall.copy(fontFamily = BricolageTitle, fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
    bodyLarge = TextStyle(fontFamily = Figtree, fontWeight = FontWeight.Normal, fontSize = 17.sp, lineHeight = 26.sp, letterSpacing = 0.1.sp),
    bodyMedium = base.bodyMedium.copy(fontFamily = Figtree, fontSize = 14.5.sp, lineHeight = 21.sp, letterSpacing = 0.1.sp),
    bodySmall = base.bodySmall.copy(fontFamily = Figtree),
    labelLarge = base.labelLarge.copy(fontFamily = Figtree, fontWeight = FontWeight.SemiBold),
    labelMedium = base.labelMedium.copy(fontFamily = Figtree, fontWeight = FontWeight.SemiBold),
    labelSmall = base.labelSmall.copy(fontFamily = Figtree, fontWeight = FontWeight.SemiBold),
)
