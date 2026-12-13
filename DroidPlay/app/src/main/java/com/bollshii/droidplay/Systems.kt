package com.bollshii.droidplay

/** Layout of the on-screen controls. */
enum class Pad { GB, GBA, NDS, N3DS, GC, WII_NUNCHUK, WII_SIDEWAYS, WII_CLASSIC }

/**
 * Extra files a core needs in the system folder: a zip from the libretro buildbot's assets
 * (`assets/system/<zipName>`), unpacked into [Dirs.system].
 */
class SystemFiles(val zipName: String, val label: String)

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
    /** Files the core needs besides itself (downloaded together with the core). */
    val systemFiles: SystemFiles? = null,
    /** The core takes input only once the frontend has set a controller on the port (retro_set_controller_port_device). */
    val needsController: Boolean = false,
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
    val DOLPHIN = Core(
        "dolphin", "Dolphin", "GPL-2.0",
        variables = mapOf(
            // OpenGL ES through LibretroDroid (the only hardware renderer DroidPlay offers).
            "dolphin_renderer" to "Hardware",
            // Touches on the picture aim the Wii Remote (LibretroDroid sends them as libretro pointer).
            "dolphin_ir_mode" to "2",
        ),
        // Dolphin's "Sys" folder (game settings, fonts, DSP code – Dolphin's own free replacements, no Nintendo BIOS).
        systemFiles = SystemFiles("Dolphin.zip", "Dolphin-Systemdateien"),
        needsController = true,
        note = "GameCube und Wii – braucht ein schnelles Handy",
    )

    val all: List<Core> get() = GameSystem.entries.flatMap { it.cores }.distinctBy { it.id }
}

/** How the Wii Remote is held / extended; decides Dolphin's Wii device and the on-screen controls. */
enum class WiiController(val label: String, val coreValue: String, val pad: Pad, val note: String) {
    NUNCHUK("Wiimote + Nunchuk", "nunchuk", Pad.WII_NUNCHUK, "für die meisten 3D-Spiele"),
    SIDEWAYS("Wiimote quer", "sideways", Pad.WII_SIDEWAYS, "z. B. für Jump'n'Runs und Rennspiele"),
    CLASSIC("Classic Controller", "classic", Pad.WII_CLASSIC, "für Spiele, die ihn unterstützen; ideal mit echtem Controller"),
}

/**
 * The supported consoles. Only the user's own game backups are played; DroidPlay ships no games, BIOS or keys.
 * [zipAllowed]: the game may be packed in a .zip (it is unpacked to the cache before the start; not for 3DS,
 * GameCube and Wii games). [bigStates]: save states are large – no automatic state when leaving.
 */
enum class GameSystem(
    val label: String,
    val short: String,
    val extensions: Set<String>,
    val cores: List<Core>,
    val pad: Pad,
    val color: Long,
    val zipAllowed: Boolean,
    val bigStates: Boolean = false,
) {
    GB("Game Boy", "GB", setOf("gb"), listOf(Cores.GAMBATTE, Cores.SAMEBOY), Pad.GB, 0xFF7C9A2D, true),
    GBC("Game Boy Color", "GBC", setOf("gbc"), listOf(Cores.GAMBATTE, Cores.SAMEBOY), Pad.GB, 0xFF8E5BD8, true),
    GBA("Game Boy Advance", "GBA", setOf("gba"), listOf(Cores.MGBA), Pad.GBA, 0xFF4C5FD7, true),
    NDS("Nintendo DS", "DS", setOf("nds"), listOf(Cores.MELONDS_DS, Cores.DESMUME), Pad.NDS, 0xFFD94F4F, true),
    N3DS("Nintendo 3DS", "3DS", setOf("3ds", "cci", "cxi", "3dsx"), listOf(Cores.AZAHAR, Cores.CITRA, Cores.PANDA3DS), Pad.N3DS, 0xFFE0A030, false, bigStates = true),
    // GameCube and Wii share most file types: Library tells them apart by the file's header (NintendoDisc).
    GC("GameCube", "GC", NintendoDisc.GC_EXTENSIONS, listOf(Cores.DOLPHIN), Pad.GC, 0xFF6C5CE7, false, bigStates = true),
    WII("Wii", "Wii", NintendoDisc.WII_EXTENSIONS, listOf(Cores.DOLPHIN), Pad.WII_NUNCHUK, 0xFF2D9CDB, false, bigStates = true);

    /** Picture rendered in 3D at its own resolution (no pixel-sharp shader). */
    val is3d: Boolean get() = this == N3DS || this == GC || this == WII

    companion object {
        fun forExtension(ext: String): GameSystem? = entries.firstOrNull { ext.lowercase() in it.extensions }
    }
}
