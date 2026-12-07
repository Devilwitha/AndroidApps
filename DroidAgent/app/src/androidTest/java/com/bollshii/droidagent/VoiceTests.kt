package com.bollshii.droidagent

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.bollshii.droidagent.system.AutoReboot
import com.bollshii.droidagent.voice.SentenceSplitter
import com.bollshii.droidagent.voice.Speaker
import com.bollshii.droidagent.voice.WakeWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Calendar
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class VoiceTests {
    private fun split(vararg chunks: String): List<String> {
        val out = mutableListOf<String>()
        val s = SentenceSplitter { out += it }
        chunks.forEach(s::add)
        s.flush()
        return out
    }

    @Test
    fun streamedTextIsSpokenSentenceBySentence() {
        val out = mutableListOf<String>()
        val s = SentenceSplitter { out += it }
        s.add("Dein Akku ist bei 80 Pro")
        assertTrue("nothing before the sentence is complete", out.isEmpty())
        s.add("zent. Er lädt gerade")
        assertEquals(listOf("Dein Akku ist bei 80 Prozent."), out)
        s.add(" mit **15 Watt**.")
        s.flush()
        assertEquals(listOf("Dein Akku ist bei 80 Prozent.", "Er lädt gerade mit 15 Watt."), out)
    }

    @Test
    fun codeAndMarkdownAreNotReadAloud() {
        val out = split("Hier das Skript:\n```bash\nrm -rf /tmp/x\n", "echo ok\n```\nFertig, alles erledigt.")
        assertEquals(listOf("Hier das Skript:", "Den Code siehst du auf dem Bildschirm.", "Fertig, alles erledigt."), out)
        assertEquals("Datei notiz.txt erstellt", Speaker.plain("- ✓ Datei `notiz.txt` **erstellt**"))
    }

    @Test
    fun listNumbersDoNotCutSentences() {
        val out = split("Ich habe drei Schritte gemacht:\n1. Logs gelesen und ausgewertet.\n2. Cache geleert.")
        assertEquals(listOf("Ich habe drei Schritte gemacht:", "1. Logs gelesen und ausgewertet.", "2. Cache geleert."), out)
    }

    @Test
    fun wakeWordIsRecognizedInManySpellings() {
        assertEquals("", WakeWord.match("Hey Bollshii"))
        assertEquals("", WakeWord.match("hey bolschi"))
        assertEquals("", WakeWord.match("Hey Boll Shi"))
        assertEquals("", WakeWord.match("hei Bolshie!"))
        assertEquals("wie voll ist mein Akku", WakeWord.match("Hey Bolschi, wie voll ist mein Akku?"))
        assertEquals("mach die Taschenlampe an", WakeWord.match("okay pollschi mach die Taschenlampe an"))
        assertEquals("", WakeWord.match("Bolschi"))
    }

    @Test
    fun ordinaryTalkDoesNotWakeTheAssistant() {
        assertNull(WakeWord.match("Hey wie geht es dir"))
        assertNull(WakeWord.match("ich gehe zum Bolzplatz"))
        assertNull(WakeWord.match("Hallo Paul schick mir das"))
        assertNull(WakeWord.match("das ist Bullshit"))
        assertNull(WakeWord.match(""))
    }

    @Test
    fun restartIsPlannedDaysAheadAtTheChosenHour() {
        val now = Calendar.getInstance().apply { set(2026, Calendar.NOVEMBER, 30, 17, 45, 12) }.timeInMillis
        val next = Calendar.getInstance().apply { timeInMillis = AutoReboot.nextTime(now, 3, 4) }
        assertEquals(2026, next.get(Calendar.YEAR))
        assertEquals(Calendar.DECEMBER, next.get(Calendar.MONTH))
        assertEquals(3, next.get(Calendar.DAY_OF_MONTH))
        assertEquals(4, next.get(Calendar.HOUR_OF_DAY))
        assertEquals(0, next.get(Calendar.MINUTE))
    }

    @Test
    fun autoModeIsTheDefault() {
        val prefs = InstrumentationRegistry.getInstrumentation().targetContext.getSharedPreferences("settings", 0)
        prefs.edit().remove("ask_before_changes_v2").commit()
        assertFalse(AppSettings(InstrumentationRegistry.getInstrumentation().targetContext).askBeforeChanges)
    }

    @Test
    fun wakeWordServiceStartsAndStops() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        inst.uiAutomation.grantRuntimePermission(ctx.packageName, android.Manifest.permission.RECORD_AUDIO)
        com.bollshii.droidagent.voice.HotwordService.start(ctx)
        val deadline = System.currentTimeMillis() + 10_000
        while (!com.bollshii.droidagent.voice.HotwordService.running && System.currentTimeMillis() < deadline) Thread.sleep(200)
        val running = com.bollshii.droidagent.voice.HotwordService.running
        com.bollshii.droidagent.voice.HotwordService.stop(ctx)
        assertTrue("Dienst läuft nicht: ${com.bollshii.droidagent.voice.HotwordService.lastHeard}", running)
    }

    /** Speaks a sentence with the emulator's text-to-speech engine (skipped if the image has none). */
    @Test
    fun speakerFinishesSpeaking() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val done = CountDownLatch(1)
        var speaker: Speaker? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            speaker = Speaker(ctx).also {
                it.onIdle = { done.countDown() }
                it.say("Hallo, das ist ein Test.")
            }
        }
        val finished = done.await(20, TimeUnit.SECONDS)
        var problem: String? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync { problem = speaker!!.problem; speaker!!.stop() }
        org.junit.Assume.assumeTrue("Keine Sprachausgabe im Emulator: $problem", problem == null || !problem!!.startsWith("Keine"))
        assertTrue("Sprachausgabe wurde nicht beendet", finished)
    }
}
