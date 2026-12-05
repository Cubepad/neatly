package com.example.neatly.data

import androidx.compose.runtime.Immutable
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
)

@Dao
interface NoteVersionDao {
    @Query("SELECT * FROM note_versions WHERE noteId = :noteId ORDER BY savedAt DESC")
    fun observe(noteId: Long): Flow<List<NoteVersion>>

    @Insert
    suspend fun insert(version: NoteVersion)

    /** Keeps only the newest [keep] versions of a note. */
    @Query(
        "DELETE FROM note_versions WHERE noteId = :noteId AND id NOT IN " +
            "(SELECT id FROM note_versions WHERE noteId = :noteId ORDER BY savedAt DESC LIMIT :keep)"
    )
    suspend fun trim(noteId: Long, keep: Int)

    @Query("DELETE FROM note_versions WHERE noteId IN (:noteIds)")
    suspend fun deleteFor(noteIds: List<Long>)
}
