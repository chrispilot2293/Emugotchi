package com.brickemupy.android.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

enum class GameCategory(val displayName: String) {
    ALL("All"),
    TAMAGOTCHI("Tamagotchi"),
    DIGIMON("Digimon"),
    VIRTUAL_PETS("Other Virtual Pets"),
    BRICK_GAMES("Brick Games"),
    LCD_GAMES("LCD Games"),
    IMPORTED("Imported")
}

@Serializable
data class BrickButtonDef(
    val name: String,
    val qtHotKeys: List<Int> = emptyList()
)

@Serializable
data class BrickDisplayDefaults(
    val motionBlur: Float = 0.6f,
    val ghostSegments: Float = 0.02f,
    val shadow: Float = 5f
)

data class BrickGameEntry(
    val id: String,
    val fileName: String,
    val displayName: String,
    val core: String,
    val clockHz: Long,
    val category: GameCategory,
    val credits: String,
    val facePathRaw: String,
    val romPathRaw: String?,
    val soundRomPathRaw: String?,
    val hasBundledRom: Boolean,
    val hasExternalRom: Boolean,
    val isImported: Boolean,
    val sourceUri: String? = null,
    val buttons: List<BrickButtonDef> = emptyList(),
    val displayDefaults: BrickDisplayDefaults = BrickDisplayDefaults(),
    val svgOutputElements: List<String> = emptyList(),
    val rawConfigJson: JsonObject? = null,
    val releaseOrder: Int = Int.MAX_VALUE,
    val releaseYear: String = "",
    val baseEntryId: String = id,
    val modelGroupId: String = id,
    val modelGroupTitle: String = displayName,
    val variantLabel: String? = null,
    val isCustomSession: Boolean = false,
    val parentRomFallbackId: String? = null,
    val defaultShellName: String = "Default Shell",
    val defaultShellAssetOverride: String? = null,
    val colorDeviceKeyOverride: String? = null
) {
    val isPlayable: Boolean
        get() = romPathRaw == null || hasBundledRom || hasExternalRom

    /** True for all cores driven by [TamaColorSession] (ARGB framebuffer cores, including monochrome T7 and Monster). */
    val usesFramebufferEngine: Boolean
        get() = core.equals("S1C33", ignoreCase = true) ||
            core.equals("GPBT03", ignoreCase = true) ||
            core.equals("SONIX_CM3", ignoreCase = true) ||
            core.equals("SONIX_PIX", ignoreCase = true) ||
            core.equals("T7_6502", ignoreCase = true) ||
            core.equals("UNSP_SMART", ignoreCase = true) ||
            core.equals("GPCE4_DMC", ignoreCase = true) ||
            core.equals("GPCE4_PENC", ignoreCase = true) ||
            core.equals("MONSTER_ROM", ignoreCase = true)

    /**
     * True ONLY for true color-screen handhelds that use full-screen circular color wrap/crop on Wear OS.
     * Tama-Go and Friends (`T7_6502`) are monochrome 4-shade LCD devices, and Tamagotchi Monster
     * (`MONSTER_ROM`) is treated as a vintage/classic arc-icon device rather than a Color Tama.
     */
    val isColorTama: Boolean
        get() = core.equals("S1C33", ignoreCase = true) ||
            core.equals("GPBT03", ignoreCase = true) ||
            core.equals("SONIX_CM3", ignoreCase = true) ||
            core.equals("SONIX_PIX", ignoreCase = true) ||
            core.equals("UNSP_SMART", ignoreCase = true) ||
            core.equals("GPCE4_DMC", ignoreCase = true) ||
            core.equals("GPCE4_PENC", ignoreCase = true)

    val isDmcColor: Boolean
        get() = core.equals("GPCE4_DMC", ignoreCase = true) ||
            core.equals("GPCE4_PENC", ignoreCase = true)

    val isPendulumColor: Boolean
        get() = core.equals("GPCE4_PENC", ignoreCase = true)

    val isMonsterRom: Boolean
        get() = core.equals("MONSTER_ROM", ignoreCase = true)

    val isTouchScreenTama: Boolean
        get() = core.equals("UNSP_SMART", ignoreCase = true)

    val isMeetsOrOnTama: Boolean
        get() = core.equals("GPBT03", ignoreCase = true)

    val isPixTama: Boolean
        get() = core.equals("SONIX_PIX", ignoreCase = true)

    val isMonochromeT7: Boolean
        get() = core.equals("T7_6502", ignoreCase = true)

    /** True for framebuffer-backed models that behave like classic/vintage arc-icon Tamagotchis on Wear OS. */
    val usesClassicArcDisplay: Boolean
        get() = isMonochromeT7 || isMonsterRom

    val isPsTama: Boolean
        get() = fileName.equals("TamagotchiPs.brick", ignoreCase = true) ||
            id.equals("tamaemu-ps", ignoreCase = true) ||
            id.equals("c0100006-51c3-4a06-9006-000000000006", ignoreCase = true) ||
            baseEntryId.equals("c0100006-51c3-4a06-9006-000000000006", ignoreCase = true) ||
            colorDeviceKeyOverride.equals("ps", ignoreCase = true)

    val is4uTama: Boolean
        get() = core.equals("S1C33", ignoreCase = true) && (
            resolvedColorKeyLower == "4u" ||
                resolvedColorKeyLower == "4u-plain" ||
                resolvedColorKeyLower == "4u_plain" ||
                resolvedColorKeyLower == "4uplus" ||
                resolvedColorKeyLower == "4u_plus" ||
                fileName.contains("4U", ignoreCase = true)
            )

    val isParadiseTama: Boolean
        get() = core.equals("SONIX_CM3", ignoreCase = true)

    val isParadiseMyLab: Boolean
        get() = isParadiseTama && (
            resolvedColorKeyLower == "paradise-mylab" ||
                resolvedColorKeyLower == "mylab" ||
                fileName.contains("MyLab", ignoreCase = true)
            )

    val isTamaGoTama: Boolean
        get() = core.equals("T7_6502", ignoreCase = true) &&
            resolvedColorKeyLower != "friends" &&
            !fileName.contains("Friends", ignoreCase = true)

    private val resolvedColorKeyLower: String
        get() = (colorDeviceKeyOverride
            ?: rawConfigJson?.get("tamaemu_device")?.toString()?.trim('"')
            ?: "").lowercase()

    /**
     * Hardware link device/protocol identifier, or null if the device has no hardware
     * linking capability (e.g. P1, P2, Angel, Morino, Umino, Mothra, Genjintch,
     * Yasashii, Mini, Pix, Brick Games, LCD Games).
     */
    val linkProtocolKey: String?
        get() = when {
            // M!x and ON/Meets/Some share IR UART protocol so ON/Meets/Some <-> ON/Meets/Some, M!x <-> M!x, and ON/Meets/Some <-> M!x all link
            core.equals("GPBT03", ignoreCase = true) -> "IR_MIX_MEETS"
            core.equals("S1C33", ignoreCase = true) && resolvedColorKeyLower == "mix" -> "IR_MIX_MEETS"
            // 4U / 4U+ link ONLY with each other via PN512 NFC
            core.equals("S1C33", ignoreCase = true) && (
                resolvedColorKeyLower == "4u" ||
                    resolvedColorKeyLower == "4u-plain" ||
                    resolvedColorKeyLower == "4u_plain" ||
                    resolvedColorKeyLower == "4uplus" ||
                    resolvedColorKeyLower == "4u_plus" ||
                    fileName.contains("4U", ignoreCase = true)
                ) -> "NFC_4U"
            // Plus Color / Hexagontchi (+C): GPIO 38 kHz IR (+C, iD, iD L only)
            core.equals("S1C33", ignoreCase = true) && (
                resolvedColorKeyLower == "plus-color" ||
                    resolvedColorKeyLower == "plus_color" ||
                    resolvedColorKeyLower == "plus-color-hexa" ||
                    resolvedColorKeyLower == "hexagontchi" ||
                    fileName.contains("PlusColor", ignoreCase = true) ||
                    fileName.contains("Hexagon", ignoreCase = true)
                ) -> "S1C33_PLUS_COLOR"
            // Tamagotchi P's: IrDA UART (P's & iD L only)
            core.equals("S1C33", ignoreCase = true) && (resolvedColorKeyLower == "ps" || isPsTama) -> "S1C33_PS"
            // Tamagotchi iD L: dual-mode IR (+C, iD, iD L, P's)
            core.equals("S1C33", ignoreCase = true) && (
                resolvedColorKeyLower == "idl" ||
                    fileName.contains("iDL", ignoreCase = true)
                ) -> "S1C33_IDL"
            // Tamagotchi iD / iD Melody: dual-mode IR (+C, iD, iD L)
            core.equals("S1C33", ignoreCase = true) -> "S1C33_ID"
            // Tamagotchi Friends links via RF/NFC BUMP; TamaTown Tama-Go links via IR (Tama-Go <-> Tama-Go)
            core.equals("T7_6502", ignoreCase = true) && (resolvedColorKeyLower == "friends" || fileName.contains("Friends", ignoreCase = true)) -> "NFC_FRIENDS"
            core.equals("T7_6502", ignoreCase = true) -> "IR_TAMAGO"
            // Tamagotchi Smart links via acoustic sound modem
            core.equals("UNSP_SMART", ignoreCase = true) -> "SOUND_SMART"
            // Tamagotchi Paradise & Paradise MyLab link via UART
            core.equals("SONIX_CM3", ignoreCase = true) -> "SONIX_CM3"
            // Digimon Color & Digimon Pendulum Color link via 2-pin contact protocol
            core.equals("GPCE4_DMC", ignoreCase = true) || core.equals("GPCE4_PENC", ignoreCase = true) -> "DMC_COLOR"
            // Connection V3 & Uratama are NOT compatible with each other!
            core.equals("SPLB32", ignoreCase = true) && (
                fileName.contains("Uratama", ignoreCase = true) ||
                    displayName.contains("Uratama", ignoreCase = true) ||
                    baseEntryId.equals("0267f172-ba08-4f59-83fa-8306a8b21a5b", ignoreCase = true)
                ) -> "SPLB32_URATAMA"
            core.equals("SPLB32", ignoreCase = true) -> "SPLB32_V3"
            // Digimon V-Pets link via 2-prong CON_DGM
            rawConfigJson?.get("peripherals")?.let { p ->
                runCatching { p.jsonObject.containsKey("CON_DGM") }.getOrDefault(false)
            } == true -> "CON_DGM"
            else -> null
        }

    /**
     * Exact hardware link compatibility matrix between two handhelds.
     *  - V3 <-> V3 only (Uratama is incompatible with V3)
     *  - Uratama <-> Uratama only
     *  - Plus Color (+C / Hexagontchi) <-> +C, iD, iD L only
     *  - iD / iD Melody <-> +C, iD, iD L only
     *  - iD L <-> +C, iD, iD L, P's only
     *  - P's <-> P's, iD L only
     *  - 4U / 4U+ <-> 4U / 4U+ only (NFC)
     *  - M!x / ON / Meets / Some <-> M!x / ON / Meets / Some (IR)
     *  - Friends <-> Friends, Smart <-> Smart, Paradise <-> Paradise/MyLab, Digimon <-> Digimon
     */
    fun canLinkWith(other: BrickGameEntry): Boolean {
        val a = linkProtocolKey ?: return false
        val b = other.linkProtocolKey ?: return false
        if (a == b) return true
        return when (a) {
            "S1C33_PLUS_COLOR" -> b == "S1C33_ID" || b == "S1C33_IDL"
            "S1C33_ID" -> b == "S1C33_PLUS_COLOR" || b == "S1C33_IDL"
            "S1C33_IDL" -> b == "S1C33_PLUS_COLOR" || b == "S1C33_ID" || b == "S1C33_PS"
            "S1C33_PS" -> b == "S1C33_IDL"
            else -> false
        }
    }

    val supportsLinking: Boolean
        get() = linkProtocolKey != null

    /** True for infrared-equipped handhelds that can communicate with physical toys via USB IrDA / Irdroid-USB. */
    val supportsHardwareIrda: Boolean
        get() = when (linkProtocolKey) {
            "SPLB32_V3", "SPLB32_URATAMA",
            "S1C33_PLUS_COLOR", "S1C33_ID", "S1C33_IDL", "S1C33_PS",
            "IR_MIX_MEETS" -> true
            else -> false
        }
}

object GameNameFormatter {
    private val tamagotchiReleaseSchedule: Map<String, Pair<Int, String>> = mapOf(
        "tamagotchip1j" to (101 to "Nov 1996"),
        "tamagotchip1" to (102 to "May 1997"),
        "tamagotchip2" to (103 to "1997 (Gen 2)"),
        "tamagotchimothra" to (104 to "Jul 1997"),
        "tamagotchiangel" to (105 to "Aug 1997"),
        "tamagotchigenjintch" to (106 to "Nov 1997"),
        "tamagotchimorino" to (107 to "Feb 1998"),
        "tamagotchiumino" to (108 to "Mar 1998"),
        "tamagotchiyasashii" to (109 to "May 1998"),
        "tamagotchitamaotch" to (110 to "May 1998"),
        "tamagotchidevilgotchi" to (111 to "Sep 1998"),
        "tamagotchimonster" to (111 to "Oct 2005 • Color"),
        "tamagotchisantaclautch" to (112 to "Nov 1998"),
        "tamagotchiv3us" to (112 to "Feb 2006"),
        "tamagotchiv3eu" to (113 to "Feb 2006"),
        "tamagotchiuratamav160" to (114 to "Jul 2006"),
        "tamagotchipluscolor" to (115 to "Nov 2008 • Color"),
        "tamagotchipluscolorhexagontchi" to (116 to "Jul 2009 • Color"),
        "tamagotchiid" to (117 to "Nov 2009 • Color"),
        "tamagotchiidmelody" to (118 to "Jul 2010 • Color"),
        "tamagotchitamago" to (119 to "Aug 2010"),
        "tamagotchiidl" to (120 to "Mar 2011 • Color"),
        "tamagotchips" to (121 to "Nov 2012 • Color"),
        "tamagotchifriends" to (122 to "Dec 2013"),
        "tamagotchi4u" to (123 to "Sep 2014 • Color"),
        "tamagotchi4uplus" to (124 to "Jul 2015 • Color"),
        "tamagotchimix" to (125 to "Jul 2016 • Color"),
        "tamagotchimini2017" to (126 to "Oct 2017"),
        "tamagotchion" to (127 to "Nov 2018 • Color"),
        "tamagotchipix" to (128 to "Jul 2021 • Color"),
        "tamagotchismart" to (129 to "Nov 2021 • Color"),
        "tamagotchiparadise" to (130 to "Jul 2025 • Color"),
        "tamagotchiparadisemylab" to (131 to "2025 • Color")
    )

    private val prettyTitles: Map<String, String> = mapOf(
        "tamagotchitamaotch" to "Tamagotchi TamaOtch",
        "tamagotchidevilgotchi" to "Devilgotchi",
        "tamagotchimonster" to "Tamagotchi Monster (Devilgotchi Color)",
        "tamagotchisantaclautch" to "Santaclautch Tamagotchi",
        "digimoncolor" to "Digimon Color",
        "digimonpendulumcolor" to "Digimon Pendulum Color",
        "tamagotchiv3eu" to "Tamagotchi Connection V3",
        "tamagotchiv3us" to "Tamagotchi Connection V3 (US)",
        "tamagotchipluscolor" to "Tamagotchi Plus Color",
        "tamagotchipluscolorhexagontchi" to "Tamagotchi Plus Color Hexagontchi",
        "tamagotchiid" to "Tamagotchi iD",
        "tamagotchiidmelody" to "Tamagotchi iD Melody",
        "tamagotchitamago" to "TamaTown Tama-Go",
        "tamagotchiidl" to "Tamagotchi iD L",
        "tamagotchips" to "Tamagotchi P's",
        "tamagotchifriends" to "Tamagotchi Friends",
        "tamagotchi4u" to "Tamagotchi 4U",
        "tamagotchi4uplus" to "Tamagotchi 4U+",
        "tamagotchimix" to "Tamagotchi M!x",
        "tamagotchion" to "Tamagotchi ON / Meets / Some",
        "tamagotchipix" to "Tamagotchi Pix",
        "tamagotchismart" to "Tamagotchi Smart",
        "tamagotchiparadise" to "Tamagotchi Paradise",
        "tamagotchiparadisemylab" to "Tamagotchi Paradise MyLab"
    )

    private val digimonReleaseSchedule: Map<String, Pair<Int, String>> = mapOf(
        "digimonv1ja" to (201 to "Jun 1997"),
        "digimonv1jb" to (202 to "Jun 1997"),
        "digimonv1es" to (203 to "Dec 1997"),
        "digimonv2j" to (204 to "Dec 1997"),
        "digimonv3j" to (205 to "Mar 1998"),
        "digimonv4j" to (206 to "May 1998"),
        "dpowerdigiviceeu101" to (207 to "2001"),
        "dtectordigiviceusv2" to (208 to "2002"),
        "digimoncolor" to (209 to "Feb 2023 • Color"),
        "digimonpendulumcolor" to (210 to "Feb 2024 • Color")
    )

    private val otherVirtualPetKeywords = listOf(
        "pikachu", "mickey",
        "apollo2in1", "apolloprince", "apollo8in1", "elfin", "puppy",
        "bigcat", "gyaoppi", "hitorikko", "minipets", "nikko"
    )

    private val brickGameKeywords = listOf(
        "e23", "e33", "e88", "es88", "keychain55", "ga878", "ga888",
        "micon", "kc32", "apollo126", "apollo18", "nugget", "brick", "mametamagotch"
    )

    private fun normalizeKey(fileName: String): String =
        fileName.removeSuffix(".brick").lowercase().replace(Regex("[^a-z0-9]"), "")

    fun formatTitle(fileName: String): String {
        val key = normalizeKey(fileName)
        prettyTitles[key]?.let { return it }
        val base = fileName.removeSuffix(".brick")
            .replace('_', ' ')
            .replace('&', ' ')
            .replace(Regex("(?<=[a-z])(?=[A-Z])"), " ")
            .replace(Regex("(?<=[0-9])(?=[A-Z])"), " ")
            .replace(Regex("(?<=[A-Za-z])(?=[0-9]+in[0-9]+)"), " ")
            .replace(Regex("([0-9]+)in([0-9]+)"), "$1-in-$2")
            .replace(Regex("\\s+"), " ")
            .trim()
        return base.replaceFirstChar { it.uppercase() }
    }

    fun categorize(fileName: String, isImported: Boolean): GameCategory {
        if (isImported) return GameCategory.IMPORTED
        val key = normalizeKey(fileName)
        if (key == "mametamagotch") return GameCategory.BRICK_GAMES
        if (key in tamagotchiReleaseSchedule || key.contains("tamagotchi")) return GameCategory.TAMAGOTCHI
        if (key in digimonReleaseSchedule || key.contains("digimon") || key.contains("digivice")) return GameCategory.DIGIMON
        if (otherVirtualPetKeywords.any { key.contains(it) }) return GameCategory.VIRTUAL_PETS
        if (brickGameKeywords.any { key.contains(it) }) return GameCategory.BRICK_GAMES
        return GameCategory.LCD_GAMES
    }

    fun releaseInfo(fileName: String): Pair<Int, String> {
        val key = normalizeKey(fileName)
        tamagotchiReleaseSchedule[key]?.let { return it }
        digimonReleaseSchedule[key]?.let { return it }
        if (key != "mametamagotch" && key.contains("tamagotchi")) return 199 to ""
        if (key.contains("digimon") || key.contains("digivice")) return 299 to ""
        return Int.MAX_VALUE to ""
    }

    fun categoryPriority(category: GameCategory): Int = when (category) {
        GameCategory.TAMAGOTCHI -> 0
        GameCategory.DIGIMON -> 1
        GameCategory.VIRTUAL_PETS -> 2
        GameCategory.BRICK_GAMES -> 3
        GameCategory.LCD_GAMES -> 4
        GameCategory.IMPORTED -> 5
        GameCategory.ALL -> 6
    }
}
