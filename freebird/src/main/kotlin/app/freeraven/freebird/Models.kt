package app.freeraven.freebird

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** Wire shapes of the FreeBird API (packages/shared). Unknown fields are ignored so a newer server still works. */

@Serializable
data class FbBot(
    val id: String,
    val name: String,
    val label: String? = null,
    val isPrimary: Boolean = false,
    val hidden: Boolean = false,
    val threadId: String,
)

@Serializable
data class FbThread(
    val id: String,
    val kind: String,
    val title: String? = null,
    val memberIds: List<String> = emptyList(),
    val updatedAt: String = "",
)

@Serializable
data class FbApproval(
    val id: String,
    val kind: String = "general",
    val summary: String = "",
    val badges: List<String> = emptyList(),
    val canAlways: Boolean = false,
)

/** One part of a message. [type] is text, reasoning, image, tool, question, error or secret. */
@Serializable
data class FbPart(
    val type: String,
    val text: String? = null,
    val name: String? = null,
    val status: String? = null,
    val result: String? = null,
    val approval: FbApproval? = null,
    val questionId: String? = null,
    val question: String? = null,
    val options: List<String>? = null,
    val answer: String? = null,
    val expired: Boolean? = null,
    val code: String? = null,
    val message: String? = null,
    val args: JsonObject? = null,
)

@Serializable
data class FbMessage(
    val id: String,
    val threadId: String,
    val role: String,
    val botId: String? = null,
    val parts: List<FbPart> = emptyList(),
    val status: String = "done",
    val createdAt: String = "",
) {
    /** All text parts joined: what the chat bubble shows. */
    val text: String get() = parts.filter { it.type == "text" }.joinToString("\n\n") { it.text.orEmpty() }

    /** Tool calls waiting for the user's decision. */
    val pendingApprovals: List<FbApproval>
        get() = parts.filter { it.type == "tool" && it.status == "pending_approval" }.mapNotNull { it.approval }

    /** Questions the bot asked that are still open. */
    val openQuestions: List<FbPart>
        get() = parts.filter { it.type == "question" && it.answer == null && it.expired != true }
}

@Serializable
internal data class BotsResponse(val bots: List<FbBot>)

@Serializable
internal data class ThreadsResponse(val threads: List<FbThread>)

@Serializable
internal data class MessagesResponse(val messages: List<FbMessage>)

@Serializable
internal data class MessageResponse(val message: FbMessage)

@Serializable
internal data class SendBody(val text: String)

@Serializable
internal data class DecisionBody(val decision: String)

@Serializable
internal data class AnswerBody(val answer: String)

@Serializable
internal data class ClaimBody(val code: String, val name: String)

@Serializable
internal data class ClaimResponse(val deviceId: String, val token: String)

@Serializable
internal data class ErrorBody(val error: ErrorDetail? = null)

@Serializable
internal data class ErrorDetail(val code: String? = null, val message: String? = null)

enum class ApprovalDecision(val wire: String) { AllowOnce("allow_once"), Always("always"), Deny("deny") }

/** What the live event stream delivers. Only the events a phone cares about are decoded; the rest become [Other]. */
sealed interface FbEvent {
    data object Hello : FbEvent
    data object Resync : FbEvent
    data class MessageCreated(val message: FbMessage) : FbEvent
    data class MessageUpdated(val message: FbMessage) : FbEvent
    data class MessageDelta(val threadId: String, val messageId: String, val text: String, val kind: String) : FbEvent
    data class Activity(val threadId: String, val activity: String) : FbEvent
    data class BotsChanged(val bot: FbBot?) : FbEvent
    data class ThreadChanged(val thread: FbThread?) : FbEvent
    data class Other(val type: String, val raw: JsonElement?) : FbEvent
}

/** Everything that can go wrong talking to FreeBird, with a message fit to show the user. */
sealed class FreeBirdException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class Unreachable(cause: Throwable) : FreeBirdException("Can't reach FreeBird. Is the PC on and on the same network?", cause)
    class Unauthorized : FreeBirdException("This phone is no longer paired. Pair it again.")
    class BadCode : FreeBirdException("The code is wrong or has expired.")
    class TooManyAttempts : FreeBirdException("Too many wrong codes. Try again in a minute.")
    class RemoteOff : FreeBirdException("Remote mode is off on that PC. Start FreeBird with MROG_REMOTE=1.")
    class Gone(message: String) : FreeBirdException(message)
    class Http(val status: Int, message: String) : FreeBirdException(message)
}


/** A saved copy of a bot's folder; rewinding puts the folder back as it was. */
@Serializable
data class FbCheckpoint(
    val id: String,
    val botId: String,
    val label: String,
    val kind: String = "reply",
    val at: String = "",
    val fileCount: Int = 0,
    val totalBytes: Long = 0,
)

@Serializable
data class FbRewindResult(val restored: Int = 0, val removed: Int = 0)

@Serializable
internal data class CheckpointsResponse(val checkpoints: List<FbCheckpoint>)
