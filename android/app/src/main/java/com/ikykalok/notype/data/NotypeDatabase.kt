package com.ikykalok.notype.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "run_logs")
data class RunLogEntity(
    @PrimaryKey val id: String,
    val timestampMillis: Long,
    val targetPackage: String?,
    val targetAppName: String?,
    val mode: String,
    val rawTranscript: String,
    val cleanedTranscript: String,
    val selectedText: String?,
    val contextSummary: String,
    val providerName: String,
    val sttModel: String,
    val llmModel: String,
    val statusMessage: String,
    val audioFilePath: String?,
    val customVocabularySnapshot: String
)

@Entity(tableName = "typewriter_drafts")
data class TypewriterDraftEntity(
    @PrimaryKey val id: String,
    val title: String,
    val content: String,
    val paperTone: String = "cream",
    val inkColor: String = "black",
    val folder: String = "",
    val pinned: Boolean = false,
    val createdAtMillis: Long,
    val updatedAtMillis: Long,
    val deletedAtMillis: Long? = null
)

@Entity(tableName = "api_providers")
data class ApiProviderEntity(
    @PrimaryKey val id: String,
    val name: String,
    val presetId: String,
    val baseUrl: String,
    val sttModel: String,
    val llmModel: String,
    val fallbackLlmModel: String,
    val supportsStt: Boolean,
    val requiresApiKey: Boolean,
    val isBuiltIn: Boolean,
    val sortOrder: Int,
    val updatedAtMillis: Long,
    val protocol: String = ProviderProtocol.OPENAI_COMPATIBLE.name,
    val customAsrConfigJson: String = ""
)

@Entity(tableName = "edit_presets")
data class EditPresetEntity(
    @PrimaryKey val id: String,
    val label: String,
    val instruction: String,
    val isBuiltIn: Boolean,
    val sortOrder: Int
)

@Entity(tableName = "voice_snippets")
data class VoiceSnippetEntity(
    @PrimaryKey val id: String,
    val trigger: String,
    val replacement: String,
    val sortOrder: Int = 0
)

@Entity(tableName = "meeting_sessions")
data class MeetingSessionEntity(
    @PrimaryKey val id: String,
    val title: String,
    val folder: String = "",
    val pinned: Boolean = false,
    val segmentsJson: String = "[]",
    val aiSummary: String = "",
    val createdAtMillis: Long,
    val updatedAtMillis: Long
)

@Dao
interface RunLogDao {
    @Query("SELECT * FROM run_logs ORDER BY timestampMillis DESC LIMIT 500")
    fun observeAll(): Flow<List<RunLogEntity>>

    @Query("SELECT * FROM run_logs ORDER BY timestampMillis DESC LIMIT 1")
    suspend fun getLatest(): RunLogEntity?

    @Query("SELECT * FROM run_logs WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): RunLogEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: RunLogEntity)

    @Query("SELECT audioFilePath FROM run_logs WHERE id NOT IN (SELECT id FROM run_logs ORDER BY timestampMillis DESC LIMIT :limit) AND audioFilePath IS NOT NULL")
    suspend fun getOverflowAudioPaths(limit: Int = MAX_RUN_LOG_ENTRIES): List<String>

    @Query("DELETE FROM run_logs WHERE id NOT IN (SELECT id FROM run_logs ORDER BY timestampMillis DESC LIMIT :limit)")
    suspend fun trimToLimit(limit: Int = MAX_RUN_LOG_ENTRIES)

    @Transaction
    suspend fun insertAndTrim(entity: RunLogEntity, maxEntries: Int = MAX_RUN_LOG_ENTRIES): List<String> {
        insert(entity)
        val overflowAudio = getOverflowAudioPaths(maxEntries)
        trimToLimit(maxEntries)
        return overflowAudio
    }

    @Query("DELETE FROM run_logs WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("SELECT audioFilePath FROM run_logs WHERE audioFilePath IS NOT NULL")
    suspend fun getAllAudioPaths(): List<String>

    @Query("DELETE FROM run_logs")
    suspend fun clearAll()

    companion object {
        const val MAX_RUN_LOG_ENTRIES = 500
    }
}

@Dao
interface TypewriterDraftDao {
    @Query("SELECT * FROM typewriter_drafts WHERE deletedAtMillis IS NULL ORDER BY pinned DESC, updatedAtMillis DESC")
    fun observeActive(): Flow<List<TypewriterDraftEntity>>

    @Query("SELECT * FROM typewriter_drafts WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): TypewriterDraftEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(draft: TypewriterDraftEntity)

    @Query("UPDATE typewriter_drafts SET deletedAtMillis = :deletedAt WHERE id = :id")
    suspend fun softDelete(id: String, deletedAt: Long)

    @Query("DELETE FROM typewriter_drafts WHERE id = :id")
    suspend fun deletePermanently(id: String)
}

@Dao
interface ApiProviderDao {
    @Query("SELECT * FROM api_providers ORDER BY sortOrder ASC, updatedAtMillis DESC")
    fun observeAll(): Flow<List<ApiProviderEntity>>

    @Query("SELECT * FROM api_providers ORDER BY sortOrder ASC, updatedAtMillis DESC")
    suspend fun getAll(): List<ApiProviderEntity>

    @Query("SELECT * FROM api_providers WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): ApiProviderEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(provider: ApiProviderEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAllIgnore(providers: List<ApiProviderEntity>)

    @Update
    suspend fun update(provider: ApiProviderEntity)

    @Query("DELETE FROM api_providers WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface EditPresetDao {
    @Query("SELECT * FROM edit_presets ORDER BY sortOrder ASC, label ASC")
    fun observeAll(): Flow<List<EditPresetEntity>>

    @Query("SELECT * FROM edit_presets ORDER BY sortOrder ASC, label ASC")
    suspend fun getAll(): List<EditPresetEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(preset: EditPresetEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAllIgnore(presets: List<EditPresetEntity>)

    @Query("DELETE FROM edit_presets WHERE id = :id AND isBuiltIn = 0")
    suspend fun deleteCustomById(id: String)
}

@Dao
interface VoiceSnippetDao {
    @Query("SELECT * FROM voice_snippets ORDER BY sortOrder ASC, trigger ASC")
    fun observeAll(): Flow<List<VoiceSnippetEntity>>

    @Query("SELECT * FROM voice_snippets ORDER BY sortOrder ASC, trigger ASC")
    suspend fun getAll(): List<VoiceSnippetEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(snippet: VoiceSnippetEntity)

    @Query("DELETE FROM voice_snippets WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface MeetingSessionDao {
    @Query("SELECT * FROM meeting_sessions ORDER BY pinned DESC, updatedAtMillis DESC")
    fun observeAll(): Flow<List<MeetingSessionEntity>>

    @Query("SELECT * FROM meeting_sessions WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): MeetingSessionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(session: MeetingSessionEntity)

    @Query("DELETE FROM meeting_sessions WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Database(
    entities = [
        RunLogEntity::class,
        TypewriterDraftEntity::class,
        ApiProviderEntity::class,
        EditPresetEntity::class,
        VoiceSnippetEntity::class,
        MeetingSessionEntity::class
    ],
    version = 2,
    exportSchema = false
)
abstract class NotypeDatabase : RoomDatabase() {
    abstract fun runLogDao(): RunLogDao
    abstract fun typewriterDraftDao(): TypewriterDraftDao
    abstract fun apiProviderDao(): ApiProviderDao
    abstract fun editPresetDao(): EditPresetDao
    abstract fun voiceSnippetDao(): VoiceSnippetDao
    abstract fun meetingSessionDao(): MeetingSessionDao

    companion object {
        @Volatile
        private var instance: NotypeDatabase? = null

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE typewriter_drafts ADD COLUMN folder TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE typewriter_drafts ADD COLUMN pinned INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE api_providers ADD COLUMN protocol TEXT NOT NULL DEFAULT 'OPENAI_COMPATIBLE'")
                db.execSQL("ALTER TABLE api_providers ADD COLUMN customAsrConfigJson TEXT NOT NULL DEFAULT ''")
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS voice_snippets (
                        id TEXT NOT NULL PRIMARY KEY,
                        trigger TEXT NOT NULL,
                        replacement TEXT NOT NULL,
                        sortOrder INTEGER NOT NULL DEFAULT 0
                    )"""
                )
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS meeting_sessions (
                        id TEXT NOT NULL PRIMARY KEY,
                        title TEXT NOT NULL,
                        folder TEXT NOT NULL DEFAULT '',
                        pinned INTEGER NOT NULL DEFAULT 0,
                        segmentsJson TEXT NOT NULL DEFAULT '[]',
                        aiSummary TEXT NOT NULL DEFAULT '',
                        createdAtMillis INTEGER NOT NULL,
                        updatedAtMillis INTEGER NOT NULL
                    )"""
                )
            }
        }

        fun getInstance(context: Context): NotypeDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    NotypeDatabase::class.java,
                    "notype.db"
                ).addMigrations(MIGRATION_1_2)
                    .fallbackToDestructiveMigrationOnDowngrade()
                    .build().also { instance = it }
            }
        }
    }
}
