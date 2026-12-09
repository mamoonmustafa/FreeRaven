package app.freeraven.freebird

/** What the chat screen shows for one thread. */
data class ChatState(
    val messages: List<FbMessage> = emptyList(),
    /** idle, queued, thinking, working or waiting_user, as FreeBird reports it. */
    val activity: String = "idle",
    /** Text streamed into a message that hasn't been finalised yet, keyed by message id. */
    val streaming: Map<String, String> = emptyMap(),
) {
    val busy get() = activity != "idle" && activity != "waiting_user" || messages.lastOrNull()?.status == "streaming"
}

/** Folds one live event into the chat for [threadId]. Events for other threads are ignored. */
fun ChatState.apply(threadId: String, event: FbEvent): ChatState = when (event) {
    is FbEvent.MessageCreated ->
        if (event.message.threadId != threadId) this else copy(messages = messages.upsert(event.message))
    is FbEvent.MessageUpdated ->
        if (event.message.threadId != threadId) this
        else copy(messages = messages.upsert(event.message), streaming = streaming - event.message.id)
    is FbEvent.MessageDelta ->
        if (event.threadId != threadId || event.kind != "text") this
        else copy(streaming = streaming + (event.messageId to (streaming[event.messageId].orEmpty() + event.text)))
    is FbEvent.Activity -> if (event.threadId != threadId) this else copy(activity = event.activity)
    else -> this
}

private fun List<FbMessage>.upsert(message: FbMessage): List<FbMessage> {
    val at = indexOfFirst { it.id == message.id }
    return if (at >= 0) toMutableList().also { it[at] = message } else this + message
}
