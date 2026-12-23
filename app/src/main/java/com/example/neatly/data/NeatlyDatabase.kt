package com.example.neatly.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.Update
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow
import com.example.neatly.security.DatabaseKey

@Dao
interface NoteDao {
    @Query("SELECT * FROM notes ORDER BY isPinned DESC, updatedAt DESC")
    fun observeAll(): Flow<List<Note>>

    @Query("SELECT * FROM notes WHERE id = :id")
    suspend fun get(id: Long): Note?

    @Query("SELECT * FROM notes")
    suspend fun getAll(): List<Note>

    @Upsert
    suspend fun upsert(note: Note): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(notes: List<Note>)

    @Update
    suspend fun updateAll(notes: List<Note>)

    @Delete
    suspend fun deleteAll(notes: List<Note>)

    @Query("DELETE FROM notes WHERE isTrashed = 1")
    suspend fun emptyTrash()

    @Query("DELETE FROM notes WHERE isTrashed = 1 AND trashedAt < :before")
    suspend fun purgeTrashedBefore(before: Long)

    @Query("SELECT * FROM notes WHERE reminderAt IS NOT NULL AND reminderAt > :now AND isTrashed = 0")
    suspend fun upcomingReminders(now: Long): List<Note>
}

@Dao
interface LabelDao {
    @Query("SELECT * FROM labels ORDER BY name COLLATE NOCASE")
    fun observeAll(): Flow<List<Label>>

    @Query("SELECT * FROM labels")
    suspend fun getAll(): List<Label>

    @Upsert
    suspend fun upsert(label: Label): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(labels: List<Label>)

    @Delete
    suspend fun delete(label: Label)
}

@Database(entities = [Note::class, Label::class, LinkPreview::class, NoteVersion::class], version = 6, exportSchema = false)
@TypeConverters(Converters::class)
abstract class NeatlyDatabase : RoomDatabase() {
    abstract fun noteDao(): NoteDao
    abstract fun labelDao(): LabelDao
    abstract fun linkPreviewDao(): LinkPreviewDao
    abstract fun versionDao(): NoteVersionDao

    companion object {
        /** v2: image attachments and repeating reminders. */
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE notes ADD COLUMN reminderRepeat TEXT NOT NULL DEFAULT 'none'")
                db.execSQL("ALTER TABLE notes ADD COLUMN images TEXT NOT NULL DEFAULT ''")
            }
        }

        /** v3: link previews (cache table + per-note toggle). */
        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE notes ADD COLUMN showLinkPreviews INTEGER NOT NULL DEFAULT 1")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `link_previews` (`url` TEXT NOT NULL, `title` TEXT, `description` TEXT, " +
                        "`imageUrl` TEXT, `siteName` TEXT, `fetchedAt` INTEGER NOT NULL, `failed` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`url`))"
                )
            }
        }

        /** v4: biometric-locked notes. */
        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE notes ADD COLUMN isLocked INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE notes ADD COLUMN sealed TEXT")
            }
        }

        /** v5: version history. */
        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `note_versions` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `noteId` INTEGER NOT NULL, " +
                        "`title` TEXT NOT NULL, `content` TEXT NOT NULL, `items` TEXT NOT NULL, `isChecklist` INTEGER NOT NULL, `savedAt` INTEGER NOT NULL)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_note_versions_noteId` ON `note_versions` (`noteId`)")
            }
        }

        /** v6: pinned notes can be put in any order. */
        private val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE notes ADD COLUMN pinOrder INTEGER NOT NULL DEFAULT 0")
            }
        }

        private const val NAME = "neatly.db"

        /** True if the file is an ordinary (unencrypted) SQLite database. */
        private fun isPlaintext(file: java.io.File): Boolean = runCatching {
            file.inputStream().use { input ->
                val header = ByteArray(16)
                input.read(header) == 16 && String(header, Charsets.US_ASCII).startsWith("SQLite format 3")
            }
        }.getOrDefault(false)

        /**
         * One-time upgrade for databases created before encryption existed: copies everything
         * into an encrypted database with sqlcipher_export, keeps the schema version, then swaps
         * the files.
         */
        private fun encryptExisting(context: Context, file: java.io.File, passphrase: String) {
            val tmp = java.io.File(file.parentFile, "neatly-encrypting.db")
            tmp.delete()
            val plain = net.zetetic.database.sqlcipher.SQLiteDatabase.openDatabase(
                file.path, "", null,
                net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READWRITE or net.zetetic.database.sqlcipher.SQLiteDatabase.CREATE_IF_NECESSARY,
                null, null,
            )
            val version = plain.version
            // Path and key are bound parameters, so they never appear in SQL text (or in SQLite's
            // own error logging if something goes wrong).
            plain.rawExecSQL("ATTACH DATABASE ? AS encrypted KEY ?", tmp.path, passphrase)
            plain.rawExecSQL("SELECT sqlcipher_export('encrypted')")
            plain.rawExecSQL("PRAGMA encrypted.user_version = $version")
            plain.rawExecSQL("DETACH DATABASE encrypted")
            plain.close()
            listOf("", "-wal", "-shm", "-journal").forEach { java.io.File(file.path + it).delete() }
            check(tmp.renameTo(file)) { "Couldn't replace database" }
        }

        private fun build(context: Context): NeatlyDatabase {
            System.loadLibrary("sqlcipher")
            val file = context.getDatabasePath(NAME)
            // The usual case: the ready-made key opens the database straight away.
            DatabaseKey.fast(context, file)?.takeIf { opens(file, it) }?.let { return room(context, it) }
            // A still-unencrypted database means no passphrase has protected anything yet, so
            // always start the migration with a brand-new one.
            if (file.exists() && isPlaintext(file)) DatabaseKey.reset(context)
            val passphrase = try {
                DatabaseKey.get(context)
            } catch (e: Exception) {
                // Only give up on genuinely unrecoverable key errors; anything else (a temporary
                // Keystore hiccup) should fail loudly rather than touch the user's data.
                val unrecoverable = e is javax.crypto.AEADBadTagException ||
                    e is java.security.UnrecoverableKeyException ||
                    e is android.security.keystore.KeyPermanentlyInvalidatedException
                if (!unrecoverable) throw e
                // The key protecting the passphrase is gone (it never leaves this device), so the
                // old database can't be opened. Keep it aside rather than deleting it.
                if (file.exists()) file.renameTo(java.io.File(file.path + ".unreadable-" + System.currentTimeMillis()))
                DatabaseKey.reset(context)
                DatabaseKey.get(context)
            }
            var key = passphrase
            if (file.exists() && isPlaintext(file)) {
                try {
                    encryptExisting(context, file, passphrase)
                } catch (e: Exception) {
                    // Never lock someone out of their notes: if the one-time encryption fails,
                    // keep using the old database for now (an empty key opens it) and retry
                    // on the next launch.
                    java.io.File(file.parentFile, "neatly-encrypting.db").delete()
                    key = ""
                }
            }
            return room(context, key).also { if (key == passphrase) prepareFastKey(context, file, passphrase) }
        }

        private fun room(context: Context, key: String): NeatlyDatabase =
            Room.databaseBuilder(context.applicationContext, NeatlyDatabase::class.java, NAME)
                .openHelperFactory(net.zetetic.database.sqlcipher.SupportOpenHelperFactory(key.toByteArray(Charsets.US_ASCII)))
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6)
                .build()

        /**
         * Tries a key without risking the file: SQLCipher's usual reaction to a database it can't
         * read is to delete it as corrupt, so this uses a handler that does nothing.
         */
        private fun opens(file: java.io.File, key: String): Boolean = runCatching {
            net.zetetic.database.sqlcipher.SQLiteDatabase.openDatabase(
                file.path, key.toByteArray(Charsets.US_ASCII), null,
                net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READWRITE,
                { _, _ -> }, null,
            ).use { db ->
                db.rawQuery("SELECT count(*) FROM sqlite_master", null).use { it.moveToFirst() }
            }
        }.getOrDefault(false)

        /** Works out the fast key quietly after this launch, ready for the next one. */
        private fun prepareFastKey(context: Context, file: java.io.File, passphrase: String) {
            kotlin.concurrent.thread(name = "db-fast-key", priority = Thread.MIN_PRIORITY) {
                Thread.sleep(4_000)
                runCatching { DatabaseKey.prepareFast(context, file, passphrase) { opens(file, it) } }
            }
        }

        /** Opens the database in the background as soon as the app starts, so it's ready for the first screen. */
        fun warmUp(context: Context) {
            kotlin.concurrent.thread(name = "db-warm-up") {
                runCatching { get(context).openHelper.writableDatabase }
            }
        }

        @Volatile private var instance: NeatlyDatabase? = null

        fun get(context: Context): NeatlyDatabase = instance ?: synchronized(this) {
            instance ?: build(context.applicationContext).also { instance = it }
        }
    }
}
