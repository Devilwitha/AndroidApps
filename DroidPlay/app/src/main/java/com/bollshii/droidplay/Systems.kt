package com.bollshii.droidplay

/** Layout of the on-screen controls. */
enum class Pad { GB, GBA, NDS, N3DS }

/**
 * A libretro emulator core. Cores are not part of the app: they are downloaded from the libretro buildbot
 * (Android builds for the device's ABI) the first time a system is played.
 */
class Core(
    val id: String,
    val name: String,
    val license: String,
    /** File name on the buildbot without ".so.zip" (some cores are published without the "_android" suffix). */
    val remoteName: String = "${id}_libretro_android",
    /** ABIs the buildbot offers this core for. */
    val abis: Set<String> = setOf("arm64-v8a", "x86_64"),
    /** Core options passed at start (libretro variables). */
    val variables: Map<String, String> = emptyMap(),
    /** Short German note shown in the settings. */
    val note: String = "",
)

object Cores {
    val GAMBATTE = Core("gambatte", "Gambatte", "GPL-2.0", note = "schnell und genau")
    val SAMEBOY = Core("sameboy", "SameBoy", "MIT", note = "sehr genau, braucht etwas mehr Leistung")
    val MGBA = Core("mgba", "mGBA", "MPL-2.0", note = "Standard für GBA")
    val MELONDS_DS = Core("melondsds", "melonDS DS", "GPL-3.0", note = "aktueller melonDS-Kern, läuft ohne BIOS")
    val DESMUME = Core(
        "desmume", "DeSmuME", "GPL-2.0",
        // Touch input arrives as libretro pointer: DeSmuME expects it as "touch" (default would be a mouse cursor).
        variables = mapOf("desmume_pointer_type" to "touch"),
        note = "Ausweichkern, falls melonDS DS ein Spiel nicht startet",
    )
    val AZAHAR = Core(
        "azahar", "Azahar", "GPL-2.0",
        remoteName = "azahar_libretro",
        abis = setOf("arm64-v8a"),
        // DroidPlay renders with OpenGL ES 3 (no Vulkan in the frontend).
        variables = mapOf("citra_graphics_api" to "OpenGL"),
        note = "Nachfolger von Citra – experimentell, braucht ein schnelles Handy",
    )
    val CITRA = Core(
        "citra", "Citra", "GPL-2.0",
        note = "älterer 3DS-Kern, Ausweichmöglichkeit",
    )
    val PANDA3DS = Core(
        "panda3ds", "Panda3DS", "GPL-3.0",
        abis = setOf("arm64-v8a"),
        note = "noch in früher Entwicklung",
    )

    val all: List<Core> get() = GameSystem.entries.flatMap { it.cores }.distinctBy { it.id }
}

/**
 * The supported consoles. Only the user's own game backups are played; DroidPlay ships no games, BIOS or keys.
 * [zipAllowed]: the game may be packed in a .zip (it is unpacked to the cache before the start; not for 3DS games).
 * [external]: the games are listed here but played in that app (no cores of DroidPlay's own then).
 */
enum class GameSystem(
    val label: String,
    val short: String,
    val extensions: Set<String>,
    val cores: List<Core>,
    val pad: Pad,
    val color: Long,
    val zipAllowed: Boolean,
    val external: ExternalApp? = null,
) {
    GB("Game Boy", "GB", setOf("gb"), listOf(Cores.GAMBATTE, Cores.SAMEBOY), Pad.GB, 0xFF7C9A2D, true),
    GBC("Game Boy Color", "GBC", setOf("gbc"), listOf(Cores.GAMBATTE, Cores.SAMEBOY), Pad.GB, 0xFF8E5BD8, true),
    GBA("Game Boy Advance", "GBA", setOf("gba"), listOf(Cores.MGBA), Pad.GBA, 0xFF4C5FD7, true),
    NDS("Nintendo DS", "DS", setOf("nds"), listOf(Cores.MELONDS_DS, Cores.DESMUME), Pad.NDS, 0xFFD94F4F, true),
    N3DS("Nintendo 3DS", "3DS", setOf("3ds", "cci", "cxi", "3dsx"), listOf(Cores.AZAHAR, Cores.CITRA, Cores.PANDA3DS), Pad.N3DS, 0xFFE0A030, false),
    // GameCube and Wii share most file types: Library tells them apart by the file's header (NintendoDisc).
    // Played in the Dolphin app (the pad is not used).
    GC("GameCube", "GC", NintendoDisc.GC_EXTENSIONS, emptyList(), Pad.GB, 0xFF6C5CE7, false, ExternalApp.DOLPHIN),
    WII("Wii", "Wii", NintendoDisc.WII_EXTENSIONS, emptyList(), Pad.GB, 0xFF2D9CDB, false, ExternalApp.DOLPHIN);

    companion object {
        fun forExtension(ext: String): GameSystem? = entries.firstOrNull { ext.lowercase() in it.extensions }
    }
}
