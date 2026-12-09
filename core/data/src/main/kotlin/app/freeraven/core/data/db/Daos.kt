package app.freeraven.core.data.db

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface BotDao {
    @Query("SELECT * FROM bots WHERE archived = 0 ORDER BY pinned DESC, name COLLATE NOCASE")
    fun observeActive(): Flow<List<BotEntity>>

    @Query("SELECT * FROM bots WHERE id = :id")
    suspend fun get(id: String): BotEntity?

    @Query("SELECT * FROM bots WHERE name LIKE '%' || :query || '%' ORDER BY name COLLATE NOCASE")
    suspend fun search(query: String): List<BotEntity>

    @Upsert suspend fun upsert(bot: BotEntity)
    @Delete suspend fun delete(bot: BotEntity)
}

@Dao
interface ConversationDao {
    @Query("SELECT * FROM conversations WHERE archived = 0 ORDER BY pinned DESC, updatedAt DESC")
    fun observeActive(): Flow<List<ConversationEntity>>

    @Query("SELECT * FROM conversations WHERE id = :id")
    suspend fun get(id: String): ConversationEntity?

    @Query("SELECT * FROM conversations WHERE id = :id")
    fun observe(id: String): Flow<ConversationEntity?>

    @Upsert suspend fun upsert(conversation: ConversationEntity)
    @Delete suspend fun delete(conversation: ConversationEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addParticipants(participants: List<ConversationParticipantEntity>)

    @Query("SELECT b.* FROM bots b JOIN conversation_participants p ON p.botId = b.id WHERE p.conversationId = :conversationId ORDER BY p.rowid")
    suspend fun participants(conversationId: String): List<BotEntity>

    @Query("UPDATE conversations SET summary = :summary, updatedAt = :now WHERE id = :id")
    suspend fun setSummary(id: String, summary: String?, now: Long)

    @Query("UPDATE conversations SET updatedAt = :now WHERE id = :id")
    suspend fun touch(id: String, now: Long)

    @Query("UPDATE conversations SET modelId = :modelId WHERE id = :id")
    suspend fun setModel(id: String, modelId: String?)

    @Query("UPDATE conversations SET title = :title WHERE id = :id")
    suspend fun setTitle(id: String, title: String)

    @Query("UPDATE conversations SET pinned = :pinned WHERE id = :id")
    suspend fun setPinned(id: String, pinned: Boolean)

    @Query("UPDATE conversations SET archived = :archived WHERE id = :id")
    suspend fun setArchived(id: String, archived: Boolean)

    /** Chat list rows: conversation, its bot and the latest message, newest first. */
    @Query(
        """SELECT c.id AS id, c.title AS title, c.pinned AS pinned, c.archived AS archived, c.updatedAt AS updatedAt,
           c.modelId AS modelId, b.id AS botId, b.name AS botName, b.avatarColor AS botColor, b.avatarIcon AS botIcon,
           (SELECT m.content FROM messages m WHERE m.conversationId = c.id ORDER BY m.createdAt DESC LIMIT 1) AS lastMessage
           FROM conversations c
           LEFT JOIN conversation_participants p ON p.conversationId = c.id
           LEFT JOIN bots b ON b.id = p.botId
           WHERE c.archived = :archived
           GROUP BY c.id
           ORDER BY c.pinned DESC, c.updatedAt DESC""",
    )
    fun observeSummaries(archived: Boolean = false): Flow<List<ConversationSummary>>
}

data class ConversationSummary(
    val id: String,
    val title: String,
    val pinned: Boolean,
    val archived: Boolean,
    val updatedAt: Long,
    val modelId: String?,
    val botId: String?,
    val botName: String?,
    val botColor: Long?,
    val lastMessage: String?,
    val botIcon: String? = null,
)

@Dao
interface MessageDao {
    @Query("SELECT * FROM messages WHERE conversationId = :conversationId ORDER BY createdAt, id")
    fun observe(conversationId: String): Flow<List<MessageEntity>>

    /** Newest [limit] messages, oldest first: the verbatim tail kept in the context window. */
    @Query("SELECT * FROM (SELECT * FROM messages WHERE conversationId = :conversationId ORDER BY createdAt DESC LIMIT :limit) ORDER BY createdAt")
    suspend fun recent(conversationId: String, limit: Int): List<MessageEntity>

    @Upsert suspend fun upsert(message: MessageEntity)

    @Query("UPDATE messages SET content = :content, status = :status WHERE id = :id")
    suspend fun updateContent(id: String, content: String, status: MessageStatus)

    @Query("SELECT * FROM messages WHERE conversationId = :conversationId ORDER BY createdAt, id")
    suspend fun all(conversationId: String): List<MessageEntity>

    @Query("DELETE FROM messages WHERE id = :id")
    suspend fun delete(id: String)

    /** Marks anything still streaming as stopped (app restart, emergency stop). */
    @Query("UPDATE messages SET status = 'STOPPED' WHERE status = 'STREAMING'")
    suspend fun stopAllStreaming(): Int
}

@Dao
interface AgentDao {
    @Query("SELECT * FROM agents ORDER BY name COLLATE NOCASE")
    fun observeAll(): Flow<List<AgentEntity>>

    @Query("SELECT * FROM agents WHERE id = :id")
    suspend fun get(id: String): AgentEntity?

    @Upsert suspend fun upsert(agent: AgentEntity)
    @Delete suspend fun delete(agent: AgentEntity)
}

@Dao
interface TaskDao {
    @Query("SELECT * FROM tasks WHERE agentId = :agentId ORDER BY createdAt DESC")
    fun observeForAgent(agentId: String): Flow<List<TaskEntity>>

    @Query("SELECT * FROM tasks WHERE status IN ('QUEUED','RUNNING','WAITING_APPROVAL') ORDER BY createdAt")
    fun observeActive(): Flow<List<TaskEntity>>

    @Upsert suspend fun upsert(task: TaskEntity)

    @Query("SELECT * FROM tasks WHERE id = :id")
    suspend fun get(id: String): TaskEntity?

    @Query("SELECT * FROM tasks WHERE id = :id")
    fun observe(id: String): Flow<TaskEntity?>

    @Query("SELECT * FROM tasks ORDER BY createdAt DESC LIMIT :limit")
    fun observeRecent(limit: Int = 100): Flow<List<TaskEntity>>

    /** Emergency stop: every unfinished task becomes STOPPED. Returns how many changed. */
    @Query("UPDATE tasks SET status = 'STOPPED', finishedAt = :now WHERE status IN ('QUEUED','RUNNING','WAITING_APPROVAL')")
    suspend fun stopAllActive(now: Long): Int
}

@Dao
interface MemoryDao {
    @Query("SELECT * FROM memories WHERE botId = :botId OR (botId IS NULL AND agentId IS NULL) ORDER BY createdAt DESC")
    suspend fun forBot(botId: String): List<MemoryEntity>

    /** A bot's or agent's own memories plus shared ones. */
    @Query("SELECT * FROM memories WHERE botId = :botId OR agentId = :agentId OR (botId IS NULL AND agentId IS NULL) ORDER BY createdAt DESC")
    suspend fun forOwner(botId: String, agentId: String): List<MemoryEntity>

    @Query("SELECT * FROM memories WHERE embedding IS NULL")
    suspend fun pendingEmbedding(): List<MemoryEntity>

    @Query("UPDATE memories SET embedding = :embedding WHERE id = :id")
    suspend fun setEmbedding(id: String, embedding: ByteArray?)

    /** Clears stored vectors, e.g. after switching to another embedding model. */
    @Query("UPDATE memories SET embedding = NULL")
    suspend fun clearEmbeddings()

    /** Knowledge files of a bot: one row per file with its chunk count. */
    @Query("SELECT source, COUNT(*) AS chunks FROM memories WHERE botId = :botId AND source LIKE 'file:%' GROUP BY source ORDER BY source")
    fun observeKnowledge(botId: String): Flow<List<KnowledgeFile>>

    @Query("DELETE FROM memories WHERE botId = :botId AND source = :source")
    suspend fun deleteSource(botId: String, source: String)

    @Upsert suspend fun upsert(memory: MemoryEntity)
    @Delete suspend fun delete(memory: MemoryEntity)
}

@Dao
interface CapabilityDao {
    @Query("SELECT * FROM capabilities ORDER BY id")
    fun observeAll(): Flow<List<CapabilityEntity>>

    @Query("SELECT * FROM capabilities WHERE id = :id")
    suspend fun get(id: String): CapabilityEntity?

    @Upsert suspend fun upsertAll(capabilities: List<CapabilityEntity>)

    @Query("UPDATE capabilities SET state = :state WHERE id = :id")
    suspend fun setState(id: String, state: CapabilityState)
}

@Dao
interface AuditDao {
    @Query("SELECT * FROM audit_log ORDER BY timestamp DESC, id DESC LIMIT :limit")
    fun observeRecent(limit: Int = 200): Flow<List<AuditEntryEntity>>

    @Insert suspend fun insert(entry: AuditEntryEntity): Long

    /** Retention: drops entries older than [before] and keeps at most [keep] rows. */
    @Query("DELETE FROM audit_log WHERE timestamp < :before OR id NOT IN (SELECT id FROM audit_log ORDER BY timestamp DESC, id DESC LIMIT :keep)")
    suspend fun prune(before: Long, keep: Int)
}

@Dao
interface ModelDao {
    @Query("SELECT * FROM models ORDER BY category, displayName")
    fun observeAll(): Flow<List<ModelEntity>>

    @Query("SELECT * FROM models WHERE id = :id")
    suspend fun get(id: String): ModelEntity?

    @Query("SELECT * FROM models WHERE status = 'INSTALLED' AND category = :category")
    suspend fun installed(category: ModelCategory): List<ModelEntity>

    @Upsert suspend fun upsert(model: ModelEntity)

    @Query("UPDATE models SET status = :status, downloadedBytes = :downloaded WHERE id = :id")
    suspend fun setProgress(id: String, status: ModelStatus, downloaded: Long)

    @Query("SELECT * FROM models WHERE status = 'QUEUED' ORDER BY queuedAt, id LIMIT 1")
    suspend fun nextQueued(): ModelEntity?

    /** A download interrupted by process death goes back to the front of the queue. */
    @Query("UPDATE models SET status = 'QUEUED' WHERE status = 'DOWNLOADING'")
    suspend fun requeueInterrupted(): Int

    @Query("SELECT COUNT(*) FROM models WHERE status IN ('QUEUED','DOWNLOADING')")
    suspend fun pendingCount(): Int

    @Query("UPDATE models SET status = :status, error = :error WHERE id = :id")
    suspend fun setStatus(id: String, status: ModelStatus, error: String?)

    @Query("DELETE FROM models WHERE id = :id")
    suspend fun delete(id: String)
}

@Dao
interface RuleDao {
    @Query("SELECT * FROM rules ORDER BY kind, createdAt")
    fun observeAll(): Flow<List<RuleEntity>>

    @Query("SELECT * FROM rules WHERE enabled = 1 ORDER BY kind, createdAt")
    suspend fun enabled(): List<RuleEntity>

    @Upsert suspend fun upsert(rule: RuleEntity)
    @Delete suspend fun delete(rule: RuleEntity)
}

@Dao
interface SkillDao {
    @Query("SELECT * FROM skills ORDER BY name COLLATE NOCASE")
    fun observeAll(): Flow<List<SkillEntity>>

    @Query("SELECT * FROM skills")
    suspend fun all(): List<SkillEntity>

    @Upsert suspend fun upsert(skill: SkillEntity)
    @Delete suspend fun delete(skill: SkillEntity)

    @Query("SELECT * FROM skill_overrides")
    fun observeOverrides(): Flow<List<SkillOverrideEntity>>

    @Query("SELECT * FROM skill_overrides")
    suspend fun overrides(): List<SkillOverrideEntity>

    @Upsert suspend fun setOverride(o: SkillOverrideEntity)
}

@Dao
interface ReportDao {
    @Query("SELECT * FROM reports ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<ReportEntity>>

    @Query("SELECT * FROM reports WHERE id = :id")
    suspend fun get(id: String): ReportEntity?

    @Query("SELECT * FROM reports WHERE taskId = :taskId LIMIT 1")
    suspend fun forTask(taskId: String): ReportEntity?

    @Upsert suspend fun upsert(report: ReportEntity)
}

/** A knowledge file attached to a bot (stored as chunks in memories). */
data class KnowledgeFile(val source: String, val chunks: Int) {
    val name: String get() = source.removePrefix("file:")
}

/** What search needs from each photo, without loading every column. */
data class PhotoVector(val id: Long, val embedding: ByteArray?, val dateTaken: Long, val latitude: Double?, val longitude: Double?)
data class PhotoStamp(val id: Long, val modified: Long, val embedModel: String?)

@Dao
interface PhotoDao {
    @Upsert suspend fun upsert(photos: List<PhotoEntity>)

    @Query("SELECT id, modified, embedModel FROM photos")
    suspend fun stamps(): List<PhotoStamp>

    @Query("DELETE FROM photos WHERE id IN (:ids)")
    suspend fun delete(ids: List<Long>)

    @Query("SELECT id, embedding, dateTaken, latitude, longitude FROM photos WHERE embedding IS NOT NULL AND embedModel = :model")
    suspend fun vectors(model: String): List<PhotoVector>

    @Query("SELECT * FROM photos WHERE id IN (:ids)")
    suspend fun byIds(ids: List<Long>): List<PhotoEntity>

    /** Photos whose OCR text contains every given word (the caller passes up to a few words). */
    /** [word] must already be escaped for LIKE (backslash before %, _ and backslash). */
    @Query("SELECT * FROM photos WHERE ocrText LIKE '%' || :word || '%' ESCAPE '\\' ORDER BY dateTaken DESC LIMIT :limit")
    suspend fun withText(word: String, limit: Int = 200): List<PhotoEntity>

    @Query("SELECT COUNT(*) FROM photos")
    fun observeCount(): Flow<Int>

    /** Photos search can find (they have a vector from this model). */
    @Query("SELECT COUNT(*) FROM photos WHERE embedModel = :model AND embedding IS NOT NULL")
    fun observeIndexed(model: String): Flow<Int>

    @Query("SELECT COUNT(*) FROM photos WHERE embedModel = :model AND embedding IS NOT NULL")
    suspend fun countIndexed(model: String): Int

    /** Photos the indexer tried but could not read (kept so they are not retried every run). */
    @Query("SELECT COUNT(*) FROM photos WHERE embedModel = :model AND embedding IS NULL")
    fun observeFailed(model: String): Flow<Int>

    @Query("DELETE FROM photos")
    suspend fun clear()
}
