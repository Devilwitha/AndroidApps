package com.bollshii.droidagent

import android.app.Application
import android.graphics.Bitmap
import android.os.SystemClock
import androidx.compose.runtime.mutableStateOf
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.bollshii.droidagent.agent.ChatItem
import com.bollshii.droidagent.agent.ChatSession
import com.bollshii.droidagent.agent.ChatStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class ChatsTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val ctx = instrumentation.targetContext
    private val app = ctx.applicationContext as Application

    /** Runs on the main thread (the chat's state lives there) and returns the result. */
    private fun <T> main(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return result!!.getOrThrow()
    }

    private fun waitFor(ms: Long, ok: () -> Boolean): Boolean {
        val end = SystemClock.uptimeMillis() + ms
        while (SystemClock.uptimeMillis() < end) {
            if (main(ok)) return true
            Thread.sleep(100)
        }
        return main(ok)
    }

    /** Everything a chat shows comes back from storage: text, image preview, tools with diff, the Claude Code session. */
    @Test
    fun storeKeepsChats() {
        val dir = File(ctx.cacheDir, "chats-test").apply { deleteRecursively() }
        val store = ChatStore(dir)
        val img = Bitmap.createBitmap(40, 30, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.RED) }
        val items = listOf(
            ChatItem.User("Wie voll ist der Speicher?", listOf(img)),
            ChatItem.Thinking(mutableStateOf("überlege")),
            ChatItem.Tool("t1", "write_file", "notiz.txt", listOf('+' to "neu", '-' to "alt"), mutableStateOf("x".repeat(10_000)), mutableStateOf(false)),
            ChatItem.Tool("t2", "run_shell", "df -h", emptyList(), mutableStateOf(null), mutableStateOf(false)),
            ChatItem.Assistant(mutableStateOf("Zu **80 %** voll.")),
            ChatItem.Notice("Unterbrochen."),
        )
        store.save("a", "Speicher", items, "sess-1")
        Thread.sleep(5)
        store.save("b", "Zweiter", listOf(ChatItem.User("Hallo")), null)

        val list = store.list()
        assertEquals(listOf("b", "a"), list.map { it.id })
        assertEquals(1, list[1].messages)
        val a = store.load("a")!!
        assertEquals("sess-1", a.planSession)
        assertEquals(6, a.items.size)
        val user = a.items[0] as ChatItem.User
        assertEquals("Wie voll ist der Speicher?", user.text)
        assertEquals(40, user.images.single().width)
        val tool = a.items[2] as ChatItem.Tool
        assertEquals(listOf('+' to "neu", '-' to "alt"), tool.diff)
        assertTrue("lange Ausgabe gekürzt", tool.output.value!!.length < 4100 && tool.output.value!!.endsWith("(gekürzt)"))
        val unfinished = a.items[3] as ChatItem.Tool
        assertEquals("(nicht beendet)", unfinished.output.value)
        assertTrue(unfinished.isError.value)
        assertEquals("Zu **80 %** voll.", (a.items[4] as ChatItem.Assistant).text.value)
        assertNull(store.load("b")!!.planSession)

        store.rename("a", "Speicher-Check")
        assertEquals("Speicher-Check", store.list().first { it.id == "a" }.title)
        assertEquals("Speicher-Check", store.load("a")!!.meta.title)
        File(dir, "index.json").writeText("kaputt")
        assertEquals("Liste aus den Chat-Dateien wiederhergestellt", setOf("a", "b"), store.list().map { it.id }.toSet())
        store.delete("b")
        assertEquals(listOf("a"), store.list().map { it.id })
        assertNull(store.load("b"))
        dir.deleteRecursively()
    }

    /** + saves the chat, the list switches back to it, and after a restart the last chat is open again. */
    @Test
    fun sessionSwitchesChats() {
        val s = main { ChatSession(app) }
        main { s.newChat() }
        main {
            s.items += ChatItem.User("Erster Chat: Wetter morgen")
            s.items += ChatItem.Assistant(mutableStateOf("Sonnig."))
        }
        val first = main { s.chatId }
        main { s.newChat() }
        assertTrue("erster Chat in der Liste", waitFor(5_000) { s.chats.any { it.id == first } })
        assertEquals("Erster Chat: Wetter morgen", main { s.chats.first { it.id == first }.title })
        assertTrue("neuer Chat ist leer", main { s.items.isEmpty() && s.chatId != first })

        main { s.items += ChatItem.User("Zweiter Chat") }
        val second = main { s.chatId }
        main { s.openChat(first) }
        assertTrue("zurück zum ersten Chat", waitFor(5_000) { s.chatId == first && s.items.size == 2 })
        assertEquals("Sonnig.", main { (s.items[1] as ChatItem.Assistant).text.value })
        assertTrue("zweiter Chat gespeichert", waitFor(5_000) { s.chats.any { it.id == second } })
        assertEquals("neuester zuerst", second, main { s.chats.first().id })

        // App restart: a new session opens the chat that was open last.
        val restarted = main { ChatSession(app) }
        assertTrue("letzter Chat nach Neustart", waitFor(5_000) { restarted.chatId == first && restarted.items.size == 2 })
        assertTrue(waitFor(5_000) { restarted.chats.any { it.id == second } })

        main { s.renameChat(first, "Wetter") }
        assertEquals("Wetter", main { s.chats.first { it.id == first }.title })
        main {
            s.deleteChat(second)
            s.deleteChat(first)
        }
        assertTrue("gelöscht, leerer Chat offen", main { s.items.isEmpty() && s.chatId != first && s.chats.none { it.id == first || it.id == second } })
        Thread.sleep(500)
        assertTrue("auch auf dem Speicher gelöscht", ChatStore(ctx).list().none { it.id == first || it.id == second })
    }

    /**
     * With the real model (only when CI passes an API key): after an app restart the engine knows nothing of the chat,
     * so the chat's text goes along with the next request – the answer still knows what was said before.
     */
    @Test
    fun realChatContinuesAfterRestart() {
        val key = InstrumentationRegistry.getArguments().getString("apiKey").orEmpty()
        assumeTrue("Kein API-Key übergeben – übersprungen", key.startsWith("sk-ant-"))
        val settings = AppSettings(ctx)
        val before = listOf(settings.backend, settings.apiKey, settings.effort)
        settings.backend = AppSettings.BACKEND_API
        settings.apiKey = key
        settings.effort = "low"
        var id = ""
        try {
            val s = main { ChatSession(app) }
            main { s.newChat() }
            main { s.send("Merke dir das Codewort Kolibri-4711. Antworte nur mit OK.") }
            assertTrue("erste Antwort", waitFor(240_000) { !s.busy })
            id = main { s.chatId }
            assertTrue(waitFor(5_000) { s.chats.any { it.id == id } })

            val r = main { ChatSession(app) }
            assertTrue("Chat nach Neustart offen", waitFor(10_000) { r.chatId == id })
            main { r.send("Wie lautete das Codewort? Antworte nur mit dem Codewort.") }
            assertTrue("zweite Antwort", waitFor(240_000) { !r.busy })
            val answer = main { r.items.filterIsInstance<ChatItem.Assistant>().lastOrNull()?.text?.value.orEmpty() }
            val notices = main { r.items.filterIsInstance<ChatItem.Notice>().joinToString { it.text } }
            assertTrue("Antwort: $answer $notices", answer.contains("4711"))
        } finally {
            if (id.isNotEmpty()) ChatStore(ctx).delete(id)
            settings.backend = before[0]
            settings.apiKey = before[1]
            settings.effort = before[2]
        }
    }
}
