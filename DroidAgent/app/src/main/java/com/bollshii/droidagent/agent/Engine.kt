package com.bollshii.droidagent.agent

/** An image sent along with a request, already scaled for Claude: base64 data and its media type (e.g. image/jpeg). */
class ImageData(val mediaType: String, val base64: String)

/** A way to answer chat requests: the Claude API with a key, or Claude Code with the user's Claude plan. */
interface ChatEngine {
    /**
     * [spoken] = the request was asked by voice and the answer will be read aloud.
     * [images] are sent before the text in the same message; [userText] may then be empty.
     */
    suspend fun run(userText: String, ui: AgentUi, spoken: Boolean = false, images: List<ImageData> = emptyList())

    /** Starts a new conversation. */
    fun reset()

    /** What the engine remembers of the current conversation (opaque), to come back to it after switching chats. */
    fun saveState(): Any?

    /** Continues a conversation from [saveState] (null = a new one). Approvals "for this session" start empty. */
    fun restoreState(state: Any?)

    /** The engine knows the conversation so far (otherwise the chat's text is sent along with the next request). */
    fun hasContext(): Boolean

    fun approveForSession(toolName: String)

    /** Stops the running request right away. */
    fun abortStream()
}
