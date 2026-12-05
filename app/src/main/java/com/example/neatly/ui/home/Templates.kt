package com.example.neatly.ui.home

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.RoundedPolygon
import com.example.neatly.data.ChecklistItem
import com.example.neatly.data.Note
import com.example.neatly.ui.theme.noteContainerColor
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class NoteTemplate(
    val name: String,
    val blurb: String,
    val icon: ImageVector,
    val shape: RoundedPolygon,
    val build: () -> Note,
)

private fun today() = SimpleDateFormat("EEEE, d MMMM", Locale.getDefault()).format(Date())
private fun items(vararg t: String) = t.map { ChecklistItem(text = it) }

val Templates = listOf(
    NoteTemplate("Daily journal", "Gratitude, highlights, tomorrow", Icons.Rounded.AutoStories, MaterialShapes.Sunny) {
        Note(
            title = today(),
            colorKey = "butter",
            content = "## Grateful for\n- \n\n## Today's highlight\n\n\n## On my mind\n\n\n## Tomorrow I will\n- ",
        )
    },
    NoteTemplate("Meeting notes", "Agenda, notes, action items", Icons.Rounded.Groups, MaterialShapes.Cookie4Sided) {
        Note(
            title = "Meeting · ${SimpleDateFormat("MMM d", Locale.getDefault()).format(Date())}",
            colorKey = "sky",
            content = "**Attendees:** \n\n## Agenda\n1. \n\n## Notes\n\n\n## Action items\n- ",
        )
    },
    NoteTemplate("Shopping list", "Tick things off as you go", Icons.Rounded.ShoppingBasket, MaterialShapes.Clover4Leaf) {
        Note(title = "Shopping", colorKey = "mint", isChecklist = true, items = items("Fruit & veg", "Bread", "Milk", ""))
    },
    NoteTemplate("Today's to‑dos", "Three things that matter", Icons.Rounded.TaskAlt, MaterialShapes.Burst) {
        Note(title = "Today", colorKey = "lavender", isChecklist = true, items = items("Most important thing", "Second thing", "Something small", ""))
    },
    NoteTemplate("Recipe", "Ingredients and method", Icons.Rounded.SoupKitchen, MaterialShapes.Flower) {
        Note(
            title = "New recipe",
            colorKey = "peach",
            content = "**Serves:**  ·  **Time:** \n\n## Ingredients\n- \n\n## Method\n1. \n\n> Notes & tweaks",
        )
    },
    NoteTemplate("Packing list", "Never forget a charger again", Icons.Rounded.Luggage, MaterialShapes.Pill) {
        Note(title = "Packing", colorKey = "orchid", isChecklist = true,
            items = items("Passport / ID", "Phone charger", "Toiletries", "Clothes", "Headphones", ""))
    },
    NoteTemplate("Idea", "Capture it before it's gone", Icons.Rounded.Lightbulb, MaterialShapes.Gem) {
        Note(title = "", colorKey = "grape", content = "# Big idea\n\n**Why it matters:** \n\n**First step:** ")
    },
    NoteTemplate("Book notes", "Quotes and takeaways", Icons.Rounded.MenuBook, MaterialShapes.Arch) {
        Note(title = "Book title", colorKey = "rose", content = "**Author:** \n\n## Key ideas\n- \n\n## Favourite quotes\n> \n\n## Rating\n★★★★☆")
    },
)

@Composable
fun TemplateSheet(
    onPick: (Note) -> Unit,
    onDismiss: () -> Unit,
    own: List<com.example.neatly.data.UserTemplate> = emptyList(),
    onDeleteOwn: (com.example.neatly.data.UserTemplate) -> Unit = {},
) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(true)) {
        Column(Modifier.padding(horizontal = 20.dp).navigationBarsPadding()) {
            Text("Start from a template", style = MaterialTheme.typography.headlineSmall)
            Text(
                if (own.isEmpty()) "A head start for the notes you write most. Save any note as a template from its ⋮ menu."
                else "A head start for the notes you write most. Hold one of yours to delete it.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(16.dp))
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(bottom = 28.dp),
            ) {
                if (own.isNotEmpty()) {
                    item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
                        Text("Your templates", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 4.dp, top = 4.dp))
                    }
                    items(own, key = { it.id }) { t ->
                        TemplateTile(
                            NoteTemplate(
                                t.name,
                                if (t.note.isChecklist) "${t.note.items.count { it.text.isNotBlank() }} items" else t.note.title.ifBlank { "Your template" },
                                Icons.Rounded.Bookmark, MaterialShapes.Cookie6Sided,
                            ) { t.note },
                            onLongClick = { onDeleteOwn(t) },
                        ) { onPick(t.build()) }
                    }
                    item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
                        Text("Built in", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 4.dp, top = 8.dp))
                    }
                }
                items(Templates) { t -> TemplateTile(t) { onPick(t.build()) } }
            }
        }
    }
}

@Composable
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
private fun TemplateTile(t: NoteTemplate, onLongClick: (() -> Unit)? = null, onClick: () -> Unit) {
    val sample = remember(t) { t.build() }
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.94f else 1f, spring(dampingRatio = Spring.DampingRatioMediumBouncy), label = "t")
    val rotation by animateFloatAsState(if (pressed) 25f else 0f, spring(dampingRatio = 0.5f), label = "r")
    Column(
        Modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(RoundedCornerShape(28.dp))
            .background(noteContainerColor(sample.colorKey))
            .combinedClickable(interactionSource = interaction, indication = androidx.compose.foundation.LocalIndication.current, onClick = onClick, onLongClick = onLongClick)
            .padding(16.dp),
    ) {
        val shape = t.shape.toShape()
        Box(
            Modifier.size(48.dp).graphicsLayer { rotationZ = rotation }.clip(shape).background(MaterialTheme.colorScheme.primary),
            contentAlignment = Alignment.Center,
        ) {
            Icon(t.icon, null, tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(24.dp).graphicsLayer { rotationZ = -rotation })
        }
        Spacer(Modifier.height(14.dp))
        Text(t.name, style = MaterialTheme.typography.titleMedium)
        Text(t.blurb, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
