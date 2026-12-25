package com.example.neatly.data

import android.content.Context
import com.example.neatly.ui.components.ImageRatios

/**
 * Makes sure every note has photo files of its own. A photo is encrypted with either the ordinary
 * key or the vault key, so a file shared by a locked and an unlocked note can't suit both.
 */
object NotePhotos {
    /** Photos copied for a new note, in the same order, and how many couldn't be copied. */
    data class Copies(val names: List<String>, val missed: Int)

    /** Copies photos for a new note that is locked ([vault]) or not. */
    suspend fun copyAll(context: Context, names: List<String>, vault: Boolean): Copies {
        val copies = names.mapNotNull { copy(context, it) }
        ImageStore.moveTo(context, copies, vault)
        return Copies(copies, names.size - copies.size)
    }

    /**
     * Re-encrypts the photos of a note that's being locked ([vault]) or unlocked. Older versions let
     * notes share a file; the note gets its own copy of any photo another note in [all] also uses.
     *
     * Returns the new names of those copies by old name, for the note to be saved with. Null if a
     * photo couldn't be copied: nothing has changed then, and the note should stay as it was.
     */
    suspend fun changeLock(context: Context, noteId: Long, names: List<String>, all: List<Note>, vault: Boolean): Map<String, String>? {
        val renamed = mutableMapOf<String, String>()
        fun others(name: String) = all.filter { it.id != noteId && name in it.images }
        for (name in names.distinct()) {
            if (others(name).isEmpty() || !ImageStore.file(context, name).exists()) continue
            val copy = copy(context, name)
            if (copy != null) renamed[name] = copy
            if (copy == null || !ImageStore.moveTo(context, listOf(copy), vault)) {
                delete(context, renamed.values)
                return null
            }
        }
        // The file left behind has to suit the notes still using it. It may not have until now.
        renamed.keys.forEach { name -> ImageStore.moveTo(context, listOf(name), vault = others(name).all { it.isLocked }) }
        ImageStore.moveTo(context, names.distinct() - renamed.keys, vault)
        return renamed
    }

    /** Deletes copies that ended up not being used. */
    fun delete(context: Context, names: Collection<String>) = names.forEach { ImageStore.file(context, it).delete() }

    private suspend fun copy(context: Context, name: String): String? = ImageStore.copy(context, name)?.also { copy ->
        // The same picture has the same shape, so the new card is the right height straight away.
        ImageRatios.get(name)?.let { ImageRatios.put(copy, it) }
    }
}
