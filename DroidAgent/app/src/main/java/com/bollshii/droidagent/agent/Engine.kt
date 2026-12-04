package com.bollshii.droidagent.agent

/** A way to answer chat requests: the Claude API with a key, or Claude Code with the user's Claude plan. */
interface ChatEngine {
    /** [spoken] = the request was asked by voice and the answer will be read aloud. */
    suspend fun run(userText: String, ui: AgentUi, spoken: Boolean = false)

    /** Starts a new conversation. */
    fun reset()

    fun approveForSession(toolName: String)

    /** Stops the running request right away. */
    fun abortStream()
}
