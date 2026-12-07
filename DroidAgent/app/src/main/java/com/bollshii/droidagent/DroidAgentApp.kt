package com.bollshii.droidagent

import android.app.Application
import android.content.Context
import com.bollshii.droidagent.agent.ChatSession

class DroidAgentApp : Application() {
    val session: ChatSession by lazy { ChatSession(this) }
}

val Context.chatSession: ChatSession get() = (applicationContext as DroidAgentApp).session
