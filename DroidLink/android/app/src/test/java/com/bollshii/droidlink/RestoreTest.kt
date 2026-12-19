package com.bollshii.droidlink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Parsing of the shell outputs that "Nach dem Neustart" (Restore.kt) relies on. */
class RestoreTest {
    private val game = "com.ubisoft.the.division.mobile.combat.shooting.open.world.rpg"

    @Test
    fun findsTheGame() {
        val list = "package:com.android.settings\npackage:$game\npackage:org.duofold.live\n"
        assertEquals(game, Restore.findGame(list))
        assertEquals("com.example.division", Restore.findGame("package:com.example.division\r\npackage:com.other"))
        assertNull(Restore.findGame("package:com.android.settings\npackage:org.duofold.live"))
    }

    @Test
    fun compatOverrides() {
        val dump = """
            ChangeId(255940284; name=OVERRIDE_LANDSCAPE_ORIENTATION_TO_REVERSE_LANDSCAPE; disabled; overridable)
            ChangeId(265464455; name=OVERRIDE_ANY_ORIENTATION; disabled; packageOverrides={com.other=false, $game=true}; rawOverrides={$game=PackageOverride(enabled=true)}; overridable)
            ChangeId(310816437; name=OVERRIDE_ANY_ORIENTATION_TO_USER; disabled; packageOverrides={$game=false}; overridable)
            ChangeId(123; name=OVERRIDE_SOMETHING_ON; overridable)
        """.trimIndent()
        assertEquals(false, Restore.compatEnabled(dump, Restore.REVERSE_LANDSCAPE, game))
        assertEquals(true, Restore.compatEnabled(dump, Restore.ANY_ORIENTATION, game))
        assertEquals(false, Restore.compatEnabled(dump, Restore.ANY_ORIENTATION, "com.other"))
        assertEquals(false, Restore.compatEnabled(dump, Restore.TO_USER, game))
        assertEquals(true, Restore.compatEnabled(dump, "OVERRIDE_SOMETHING_ON", game))
        assertNull(Restore.compatEnabled(dump, "OVERRIDE_NOT_ON_THIS_PHONE", game))
    }

    @Test
    fun duoFoldLiveNotification() {
        val dump = """
              NotificationRecord(0x0a1b2c3d: pkg=org.duofold.live user=UserHandle{0} id=220 tag=null importance=3 key=0|org.duofold.live|220|null|10345: Notification(channel=support))
                    android.text=String (Support the project)
              NotificationRecord(0x0b1b2c3d: pkg=org.duofold.live user=UserHandle{0} id=112 tag=null importance=2 key=0|org.duofold.live|112|null|10345: Notification(channel=fold))
                    android.text=String (Live hinge control active)
              NotificationRecord(0x0c1b2c3d: pkg=com.other user=UserHandle{0} id=112 tag=null importance=2 key=0|com.other|112|null|10111: Notification(channel=x))
                    android.text=String (Shizuku connection unavailable)
        """.trimIndent()
        assertEquals(Restore.DUO_ACTIVE, Restore.notificationText(dump, Restore.DUO, 112))
        assertEquals("Shizuku connection unavailable", Restore.notificationText(dump, "com.other", 112))
        assertNull(Restore.notificationText(dump, "com.missing", 112))
        assertTrue(Restore.needsRestart("Shizuku connection unavailable — check whether Shizuku says Running"))
        assertTrue(Restore.needsRestart("Waiting for privileged access: RemoteException"))
        assertFalse(Restore.needsRestart("Fold animation disabled"))
    }

    @Test
    fun accessibilityServices() {
        val setting = "com.bollshii.droidisland/com.bollshii.droidisland.IslandAccessibilityService:org.duofold.live/.StandaloneService"
        val list = Restore.services(setting)
        assertEquals(2, list.size)
        assertTrue(list.any { Restore.sameComponent(it, Restore.DUO_A11Y) })
        assertTrue(list.any { Restore.sameComponent(it, Restore.ISLAND_A11Y) })
        assertTrue(Restore.services("null").isEmpty())
        assertTrue(Restore.services("").isEmpty())
        assertTrue(Restore.crashed("     Crashed services:{ComponentInfo{org.duofold.live/org.duofold.live.StandaloneService}}", Restore.DUO_A11Y))
        assertFalse(Restore.crashed("     Crashed services:{}", Restore.DUO_A11Y))
    }
}
