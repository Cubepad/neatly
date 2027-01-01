package com.example.neatly.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.DirectionsRun
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.automirrored.rounded.Label
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.FilledIconToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.example.neatly.data.Label as NoteLabel
import com.example.neatly.data.LabelIcons
import com.example.neatly.ui.theme.LocalDarkTheme
import com.example.neatly.ui.theme.labelContainer
import com.example.neatly.ui.theme.labelTint

/** How each of [LabelIcons] looks here, and what screen readers call it. */
private fun iconFor(key: String?): Pair<ImageVector, String> = when (key) {
    "star" -> Icons.Rounded.Star to "Star"
    "heart" -> Icons.Rounded.Favorite to "Heart"
    "flag" -> Icons.Rounded.Flag to "Flag"
    "home" -> Icons.Rounded.Home to "Home"
    "work" -> Icons.Rounded.Work to "Work"
    "school" -> Icons.Rounded.School to "School"
    "book" -> Icons.AutoMirrored.Rounded.MenuBook to "Book"
    "idea" -> Icons.Rounded.Lightbulb to "Idea"
    "person" -> Icons.Rounded.Person to "Person"
    "people" -> Icons.Rounded.Group to "People"
    "money" -> Icons.Rounded.Payments to "Money"
    "shopping" -> Icons.Rounded.ShoppingCart to "Shopping"
    "food" -> Icons.Rounded.Restaurant to "Food"
    "coffee" -> Icons.Rounded.LocalCafe to "Coffee"
    "travel" -> Icons.Rounded.Flight to "Travel"
    "car" -> Icons.Rounded.DirectionsCar to "Car"
    "calendar" -> Icons.Rounded.CalendarMonth to "Calendar"
    "fitness" -> Icons.AutoMirrored.Rounded.DirectionsRun to "Fitness"
    "health" -> Icons.Rounded.MonitorHeart to "Health"
    "music" -> Icons.Rounded.MusicNote to "Music"
    "film" -> Icons.Rounded.Movie to "Film"
    "camera" -> Icons.Rounded.PhotoCamera to "Camera"
    "game" -> Icons.Rounded.SportsEsports to "Game"
    "code" -> Icons.Rounded.Code to "Code"
    "tools" -> Icons.Rounded.Build to "Tools"
    "nature" -> Icons.Rounded.Park to "Nature"
    "pet" -> Icons.Rounded.Pets to "Pet"
    "globe" -> Icons.Rounded.Public to "Globe"
    "key" -> Icons.Rounded.Key to "Key"
    else -> Icons.AutoMirrored.Rounded.Label to "Label"
}

val NoteLabel?.vector: ImageVector get() = iconFor(this?.icon).first

/** The colour of a label's icon, or [otherwise] if it has none of its own. */
@Composable
fun NoteLabel?.tint(otherwise: Color): Color = labelTint(this?.color, LocalDarkTheme.current) ?: otherwise

/** A label on a note. */
@Composable
fun LabelChip(label: NoteLabel, onClick: (() -> Unit)? = null) = MetaChip(
    text = label.name,
    icon = { Icon(label.vector, null, Modifier.size(14.dp), tint = label.tint(MaterialTheme.colorScheme.onSurface)) },
    container = labelContainer(label.color, LocalDarkTheme.current) ?: MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f),
    onClick = onClick,
)

/** Choose a label's colour and icon. Each choice is saved straight away. */
@Composable
fun LabelLookSheet(label: NoteLabel, onChange: (NoteLabel) -> Unit, onDismiss: () -> Unit) {
    val haptics = rememberHaptics()
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(true)) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 32.dp).navigationBarsPadding()) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(label.vector, null, Modifier.size(28.dp), tint = label.tint(MaterialTheme.colorScheme.onSurfaceVariant))
                Text(label.name, style = MaterialTheme.typography.titleLarge)
            }
            Text("Colour", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 20.dp, bottom = 12.dp))
            ColorSwatches(label.color ?: "default", { onChange(label.copy(color = it)) })
            Text("Icon", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 24.dp, bottom = 8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val chosen = label.icon?.takeIf { it in LabelIcons.all } ?: LabelIcons.DEFAULT
                LabelIcons.all.forEach { key ->
                    val (vector, name) = iconFor(key)
                    FilledIconToggleButton(
                        checked = key == chosen,
                        onCheckedChange = { haptics.tick(); onChange(label.copy(icon = key)) },
                        shapes = IconButtonDefaults.toggleableShapes(),
                        colors = IconButtonDefaults.filledIconToggleButtonColors(
                            containerColor = Color.Transparent, contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            checkedContainerColor = MaterialTheme.colorScheme.primary, checkedContentColor = MaterialTheme.colorScheme.onPrimary,
                        ),
                        modifier = Modifier.size(48.dp).semantics { contentDescription = name },
                    ) { Icon(vector, null) }
                }
            }
            Spacer(Modifier.size(8.dp))
        }
    }
}
