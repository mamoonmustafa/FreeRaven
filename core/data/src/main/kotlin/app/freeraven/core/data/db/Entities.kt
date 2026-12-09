package app.freeraven.core.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

// FreeRaven's tables (see docs/ARCHITECTURE.md, "Data"). IDs are UUID strings unless noted.
// Timestamps are epoch milliseconds.

/** A conversational identity: persona, model, voice, tools. */
@Entity(tableName = "bots")
data class BotEntity(
    @PrimaryKey val id: String,
    val name: String,
    val avatarColor: Long,
    val personality: String,
    val systemPrompt: String,
    /** Installed model id or "cloud:<provider>/<model>"; null = app default. */
    val modelId: String?,
    val voiceId: String?,
    /** Capability ids this bot may use. Ungranted tools are never shown to its model. */
    val toolIds: List<String>,
    val pinned: Boolean = false,
    val archived: Boolean = false,
    val createdAt: Long,
    val updatedAt: Long,
    /** Avatar icon name (RavenIcons.AVATARS); null shows the first letter. Added in database v3. */
    @androidx.room.ColumnInfo(defaultValue = "NULL") val avatarIcon: String? = null,
)

@Entity(tableName = "conversations")
data class ConversationEntity(
    @PrimaryKey val id: String,
    val title: String,
    val isGroup: Boolean = false,
    val pinned: Boolean = false,
    val archived: Boolean = false,
    /** Running summary of older turns (context management). */
    val summary: String? = null,
    /** Model chosen in this chat's picker; null = use the bot's model. */
    val modelId: String? = null,
    val createdAt: Long,
    val updatedAt: Long,
)

/** Which bots take part in a conversation (one for a normal chat, several for a group). */
@Entity(
    tableName = "conversation_participants",
    primaryKeys = ["conversationId", "botId"],
    foreignKeys = [
        ForeignKey(ConversationEntity::class, ["id"], ["conversationId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(BotEntity::class, ["id"], ["botId"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [Index("botId")],
)
data class ConversationParticipantEntity(
    val conversationId: String,
    val botId: String,
)

enum class MessageRole { USER, BOT, TOOL, SYSTEM }
enum class MessageStatus { STREAMING, DONE, FAILED, STOPPED }

@Entity(
    tableName = "messages",
    foreignKeys = [ForeignKey(ConversationEntity::class, ["id"], ["conversationId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("conversationId", "createdAt")],
)
data class MessageEntity(
    @PrimaryKey val id: String,
    val conversationId: String,
    val role: MessageRole,
    /** Bot that wrote it (BOT) or ran it (TOOL); null for USER/SYSTEM. */
    val botId: String?,
    val content: String,
    /** JSON: screenshots, report cards, approval decisions. */
    val attachmentsJson: String? = null,
    val status: MessageStatus = MessageStatus.DONE,
    val createdAt: Long,
)

/** A worker that executes tasks. */
@Entity(tableName = "agents")
data class AgentEntity(
    @PrimaryKey val id: String,
    val name: String,
    val description: String,
    val modelId: String?,
    val maxSteps: Int = 12,
    val toolIds: List<String>,
    /** "own", "shared", or a bot id whose memory it shares. */
    val memoryScope: String = "own",
    /** Recurrence rule; null = manual only. */
    val schedule: String? = null,
    val enabled: Boolean = true,
    val createdAt: Long,
)

enum class TaskStatus { QUEUED, RUNNING, WAITING_APPROVAL, DONE, FAILED, STOPPED }

@Entity(
    tableName = "tasks",
    foreignKeys = [ForeignKey(AgentEntity::class, ["id"], ["agentId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("agentId"), Index("status")],
)
data class TaskEntity(
    @PrimaryKey val id: String,
    val agentId: String,
    val conversationId: String?,
    val requestedByBotId: String?,
    val prompt: String,
    val status: TaskStatus = TaskStatus.QUEUED,
    /** JSON list of steps (plan, tool calls, observations). */
    val stepsJson: String = "[]",
    /** Final answer or report id. */
    val result: String? = null,
    val createdAt: Long,
    val startedAt: Long? = null,
    val finishedAt: Long? = null,
)

@Entity(tableName = "memories", indices = [Index("botId"), Index("agentId")])
data class MemoryEntity(
    @PrimaryKey val id: String,
    /** Owner; both null = shared memory. */
    val botId: String?,
    val agentId: String?,
    val content: String,
    /** "chat", "file:<name>", "agent:<task id>"… */
    val source: String,
    /** float32 little-endian embedding vector; null until embedded. */
    val embedding: ByteArray? = null,
    val createdAt: Long,
    val lastUsedAt: Long? = null,
) {
    // ByteArray needs content equality for data-class semantics.
    override fun equals(other: Any?): Boolean =
        other is MemoryEntity && id == other.id && botId == other.botId && agentId == other.agentId &&
            content == other.content && source == other.source &&
            (embedding?.contentEquals(other.embedding) ?: (other.embedding == null)) &&
            createdAt == other.createdAt && lastUsedAt == other.lastUsedAt

    override fun hashCode(): Int = id.hashCode()
}

enum class CapabilityMethod { NATIVE_API, INTENT, OFFICIAL_API, MCP, ACCESSIBILITY, SHELL }
enum class CapabilityRisk { READ, REVERSIBLE, SENSITIVE }
enum class CapabilityState {
    AVAILABLE, GRANTED, NEEDS_PERMISSION, SPECIAL_ACCESS, CONNECTOR_REQUIRED, SHIZUKU_REQUIRED, ASK_EACH_TIME,
}

/** Persisted state of the capability registry. */
@Entity(tableName = "capabilities")
data class CapabilityEntity(
    /** e.g. "calendar.create_event". */
    @PrimaryKey val id: String,
    val method: CapabilityMethod,
    val risk: CapabilityRisk,
    val state: CapabilityState,
    val androidPermissions: List<String>,
    val enabled: Boolean = true,
)

enum class ActorType { USER, BOT, AGENT }
enum class AuditResult { OK, DENIED, FAILED, STOPPED }

@Entity(tableName = "audit_log", indices = [Index("timestamp")])
data class AuditEntryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val timestamp: Long,
    val actorType: ActorType,
    val actorId: String?,
    /** Capability id, or an event such as "emergency_stop". */
    val action: String,
    val argumentsJson: String?,
    val result: AuditResult,
    val detail: String? = null,
)

enum class RuleKind { GUARDRAIL, DO }

/**
 * A user rule. Guardrails are never-do, do rules are always-do; both
 * apply to every request in their scope.
 */
@Entity(tableName = "rules")
data class RuleEntity(
    @PrimaryKey val id: String,
    val kind: RuleKind,
    /** The rule in the user's words, at most ~200 characters. */
    val text: String,
    /** "all", or a JSON list of bot/agent ids it applies to. */
    val scope: String = "all",
    val enabled: Boolean = true,
    /** Structured, code-enforced form of a guardrail (Phase 3): capability + condition + effect. */
    val enforcedJson: String? = null,
    val createdAt: Long,
    val updatedAt: Long,
)

/** A skill written or imported by the user. Built-in skills ship as an asset and are not stored here. */
@Entity(tableName = "skills")
data class SkillEntity(
    @PrimaryKey val id: String,
    val name: String,
    /** One line, used to pick the skill automatically. */
    val description: String,
    val instructions: String,
    /** Tool names the skill may use. */
    val toolNames: List<String>,
    val enabled: Boolean = true,
    val createdAt: Long,
    val updatedAt: Long,
)

/** Settings for built-in skills (only the on/off switch is stored). */
@Entity(tableName = "skill_overrides")
data class SkillOverrideEntity(
    @PrimaryKey val skillId: String,
    val enabled: Boolean,
)

/** The structured result of an agent task. */
@Entity(
    tableName = "reports",
    foreignKeys = [ForeignKey(TaskEntity::class, ["id"], ["taskId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("taskId")],
)
data class ReportEntity(
    @PrimaryKey val id: String,
    val taskId: String,
    val title: String,
    /** JSON: summary, findings, sources, steps, notVerified. */
    val bodyJson: String,
    val createdAt: Long,
)

// Stored by name, so a new value needs no migration. IMAGE: image generation (Jeveration).
enum class ModelCategory { CHAT, VISION, STT, TTS, EMBEDDING, UTILITY, IMAGE }
enum class ModelStatus { NOT_INSTALLED, QUEUED, DOWNLOADING, INSTALLED, FAILED }

/** Local state of a catalog model: download progress and where it lives. */
@Entity(tableName = "models")
data class ModelEntity(
    @PrimaryKey val id: String,
    val category: ModelCategory,
    val displayName: String,
    val fileName: String,
    val sizeBytes: Long,
    val sha256: String?,
    val status: ModelStatus = ModelStatus.NOT_INSTALLED,
    val downloadedBytes: Long = 0,
    /** Directory (or file, for imports) the model lives in. */
    val localPath: String? = null,
    val installedAt: Long? = null,
    /** When the user tapped Download; the queue runs oldest first. */
    val queuedAt: Long? = null,
    /** Last failure shown to the user (checksum mismatch, no space…). */
    val error: String? = null,
    /** True for GGUF files the user imported instead of downloading from the catalog. */
    val imported: Boolean = false,
)

/**
 * One photo in the gallery search index. The photo itself stays in the
 * gallery; this keeps what search needs: an image embedding, OCR text, date and place.
 */
@Entity(tableName = "photos", indices = [Index("dateTaken")])
data class PhotoEntity(
    /** MediaStore id. */
    @PrimaryKey val id: Long,
    val uri: String,
    val dateTaken: Long,
    /** MediaStore DATE_MODIFIED (seconds); a change means the photo is indexed again. */
    val modified: Long,
    val width: Int,
    val height: Int,
    /** Album (MediaStore bucket), e.g. "Camera" or "Screenshots". */
    val album: String?,
    val latitude: Double? = null,
    val longitude: Double? = null,
    /** Text found in the image (receipts, signs, screenshots). */
    val ocrText: String? = null,
    /** Image embedding, float32 little-endian, L2-normalised. */
    val embedding: ByteArray? = null,
    /** Catalog id of the model that made [embedding]; a different model means re-indexing. */
    val embedModel: String? = null,
    val indexedAt: Long,
) {
    override fun equals(other: Any?) = other is PhotoEntity && other.id == id && other.modified == modified && other.indexedAt == indexedAt
    override fun hashCode() = id.hashCode()
}
