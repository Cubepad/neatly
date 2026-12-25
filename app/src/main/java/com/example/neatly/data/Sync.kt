package com.example.neatly.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import java.util.UUID

/**
 * What lets two devices agree on which note is which. Row ids only mean something on this device,
 * so every note and label also has a [Note.syncId] that never changes and is never reused, and a
 * [Note.changedAt] that moves on with every change (including pins, labels and colours, which don't
 * count as edits for [Note.updatedAt]).
 *
 * The stored row owns both. The daos set them on every write and ignore what the caller passes, so
 * copying a note in memory can't copy its identity.
 */
object SyncId {
    private val valid = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")

    fun new(): String = UUID.randomUUID().toString()

    /** An id from a file, or "" if it isn't one. Ids end up in file names, so nothing else may pass. */
    fun clean(raw: String): String = raw.lowercase().takeIf(valid::matches).orEmpty()

    /** SQL for a new random id, different for every row. */
    const val SQL = "lower(hex(randomblob(4)) || '-' || hex(randomblob(2)) || '-4' || substr(hex(randomblob(2)), 2) || '-' || " +
        "substr('89ab', 1 + (random() & 3), 1) || substr(hex(randomblob(2)), 2) || '-' || hex(randomblob(6)))"
}

/** Remembers that something was deleted for good, so another device's old copy can't bring it back. */
@Entity(tableName = "deletions")
data class Deletion(@PrimaryKey val syncId: String, val kind: String, val deletedAt: Long) {
    companion object {
        const val NOTE = "note"
        const val LABEL = "label"
    }
}

/** The parts of a stored row that a write must not lose. */
data class SyncRow(val id: Long, val syncId: String, val changedAt: Long)

/** What the sync engine remembers: each note and label with its stamps, and which files it has read. See sync/Syncer.kt. */
@Entity(tableName = "sync_records", primaryKeys = ["kind", "id"])
data class SyncRecord(val kind: String, val id: String, val data: String)

@Dao
interface SyncDao {
    @Transaction
    suspend fun all(kind: String): List<SyncRecord> = shortRows(kind, PIECE) + longIds(kind, PIECE).map { id ->
        // Android can't read a row over 2 MB in one go.
        SyncRecord(kind, id, buildString { do { val more = piece(kind, id, length + 1, PIECE); append(more) } while (more.length == PIECE) })
    }

    @Query("SELECT * FROM sync_records WHERE kind = :kind AND length(data) <= :max")
    suspend fun shortRows(kind: String, max: Int): List<SyncRecord>

    @Query("SELECT id FROM sync_records WHERE kind = :kind AND length(data) > :max")
    suspend fun longIds(kind: String, max: Int): List<String>

    @Query("SELECT substr(data, :from, :max) FROM sync_records WHERE kind = :kind AND id = :id")
    suspend fun piece(kind: String, id: String, from: Int, max: Int): String

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(record: SyncRecord)

    @Query("DELETE FROM sync_records WHERE kind = :kind AND id = :id")
    suspend fun remove(kind: String, id: String)

    @Query("DELETE FROM sync_records")
    suspend fun clear()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putDeletion(deletion: Deletion)

    private companion object { const val PIECE = 400_000 }
}

interface DeletionQueries {
    @Query("SELECT * FROM deletions")
    suspend fun deletions(): List<Deletion>

    @Query("SELECT deletedAt FROM deletions WHERE syncId = :syncId")
    suspend fun deletedAt(syncId: String): Long?

    @Query("DELETE FROM deletions WHERE syncId = :syncId")
    suspend fun forgetDeletion(syncId: String)

    /** Clears any record that [syncId] was deleted, and returns a change time that beats it. */
    suspend fun revive(syncId: String): Long {
        val deleted = deletedAt(syncId) ?: return System.currentTimeMillis()
        forgetDeletion(syncId)
        return maxOf(System.currentTimeMillis(), deleted + 1)
    }
}
