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

    fun approveForSession(toolName: String)

    /** Stops the running request right away. */
    fun abortStream()
}
