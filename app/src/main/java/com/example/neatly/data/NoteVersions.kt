package com.example.neatly.data

import androidx.compose.runtime.Immutable
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** An earlier version of a note, saved before an editing session changed it. */
@Immutable
@Entity(tableName = "note_versions", indices = [Index("noteId")])
data class NoteVersion(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val noteId: Long,
    val title: String,
    val content: String,
    val items: List<ChecklistItem>,
    val isChecklist: Boolean,
    val savedAt: Long = System.currentTimeMillis(),
    /** Text that couldn't be merged with another device's, rather than an ordinary earlier version. */
    @ColumnInfo(defaultValue = "0") val isConflict: Boolean = false,
    /** For those, the name of the device it was written on. */
    @ColumnInfo(defaultValue = "") val writtenOn: String = "",
)

@Dao
interface NoteVersionDao {
    @Query("SELECT * FROM note_versions WHERE noteId = :noteId ORDER BY savedAt DESC")
    fun observe(noteId: Long): Flow<List<NoteVersion>>

    @Query("SELECT * FROM note_versions WHERE noteId = :noteId ORDER BY savedAt")
    suspend fun get(noteId: Long): List<NoteVersion>

    @Insert
    suspend fun insert(version: NoteVersion)

    /** Keeps only the newest [keep] versions of a note, letting go of ordinary ones before text saved from a conflict. */
    @Query(
        "DELETE FROM note_versions WHERE noteId = :noteId AND id NOT IN " +
            "(SELECT id FROM note_versions WHERE noteId = :noteId ORDER BY isConflict DESC, savedAt DESC, id DESC LIMIT :keep)"
    )
    suspend fun trim(noteId: Long, keep: Int)

    @Query("DELETE FROM note_versions WHERE noteId IN (:noteIds)")
    suspend fun deleteFor(noteIds: List<Long>)
}
