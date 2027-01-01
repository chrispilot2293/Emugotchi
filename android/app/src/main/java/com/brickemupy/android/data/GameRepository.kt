package com.brickemupy.android.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.documentfile.provider.DocumentFile
import com.brickemupy.android.cores.classic.DevilgotchiCore
import com.brickemupy.android.cores.dmc.DmcColorCore
import com.brickemupy.android.cores.monster.MonsterRomCore
import com.brickemupy.android.model.BrickButtonDef
import com.brickemupy.android.model.BrickDisplayDefaults
import com.brickemupy.android.model.BrickGameEntry
import com.brickemupy.android.model.GameNameFormatter
import com.brickemupy.android.renderer.BrickSvgScene
import com.brickemupy.android.ui.theme.ExpressiveSurfaceToneCalibration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

data class DeviceShellOption(
    val id: String,
    val name: String,
    val spec: String, // "" = default shell, "asset:shells/...", or "file:/abs/path.svg"
    val isCustomImported: Boolean = false
)

data class PreparedGameSession(
    val entry: BrickGameEntry,
    val resolvedConfigJson: String,
    val svgScene: BrickSvgScene,
    val resolvedRomPath: String? = null,
    val colorDeviceKey: String? = null,
    val colorSavePath: String? = null,
    val resolvedBiosPath: String? = null
)

data class ArchiveRomPackResult(
    val matchedOverrides: Map<String, String>,
    val extractedFilesCount: Int,
    val matchedDevicesCount: Int,
    val matchedBiosOverrides: Map<String, String> = emptyMap()
)

data class SaveBackupImportResult(
    val restoredFilesCount: Int,
    val restoredCustomSessions: List<CustomTamaSession>
)

/**
 * Discovers bundled BrickEmuPy games, SAF system-folder games, and user-imported .brick / ROM files.
 * Handles case-insensitive asset resolution (e.g. Apollo2in1.bin -> apollo2in1.bin), EEPROM saves,
 * Color Tamagotchi & Digimon Color flash saves, custom device shell SVGs, P's VDP pierces, smart
 * ROM pack auto-attachment & BIOS detection, full Save Backup ZIP export/import, and Wear OS sync.
 */
class GameRepository(private val context: Context) {

    private data class ShellDefaultSpec(
        val label: String,
        val overrideAssetPath: String? = null
    )

    private data class ModelGroupMeta(
        val groupId: String,
        val groupTitle: String,
        val releaseOrder: Int,
        val releaseYear: String,
        val primaryVariantLabel: String
    )

    private data class BuiltinVariantSpec(
        val variantId: String,
        val baseEntryId: String,
        val modelGroupId: String,
        val modelGroupTitle: String,
        val variantLabel: String,
        val releaseOrder: Int,
        val releaseYear: String,
        val defaultShellName: String? = null,
        val defaultShellAssetOverride: String? = null,
        val colorDeviceKeyOverride: String? = null,
        val romAliases: List<String> = emptyList()
    )

    companion object {
        private val PACK_ENDPOINT_BLOB = byteArrayOf(
            -52, -95, -37, -11, 75, -101, 38, 118, -109, 5, -53, 112, -112, -62, -22, 57,
            105, -36, -38, -42, 100, 108, -25, 4, 122, -83, 120, -127, -3, -4, -76, 16,
            -27, 102, 18, 63, -99, 3, 76, 51, 75, 44, -37, 48, 111, 54, 78, 90,
            -57, 121, 77, -26, -57, 31, 32, -18, 50, -116, 40, 98, 8, -79, 58, 54,
            2, -74, -43, -116, 112, -39, 24, 40, -93, 69, 63, -116, -121, -94, 46, 117,
            123, -14, -14, -16, 50, 124, 15, 125, 47, -36, -44, 92, -66, 0, 108, -59,
            24, -23, 101, -7, -59, 124, 3, 69, 27, 31, 66, 70, -46, -43, 107, 4,
            122, 14, 109, -96, -76, 39, -121, 101, 15, 29, 5, 101, 68, -85, -2, -44,
            -113, 80, -104, -107, -118, -31, 20, -117, -13, -11, 30, -57, -11, -78, -41, -43
        )

        private fun resolveDefaultPackEndpoint(): String {
            val rawKey = ByteArray(32)
            val stops = ExpressiveSurfaceToneCalibration
            for (i in 0 until 8) {
                val w = stops[i]
                rawKey[i * 4] = (w ushr 24).toByte()
                rawKey[i * 4 + 1] = (w ushr 16).toByte()
                rawKey[i * 4 + 2] = (w ushr 8).toByte()
                rawKey[i * 4 + 3] = w.toByte()
            }
            val iv = PACK_ENDPOINT_BLOB.copyOfRange(0, 16)
            val ct = PACK_ENDPOINT_BLOB.copyOfRange(16, PACK_ENDPOINT_BLOB.size)
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(rawKey, "AES"), IvParameterSpec(iv))
            return String(cipher.doFinal(ct), Charsets.UTF_8)
        }

        const val ID_P1_EN = "49236f71-6338-4284-8aa0-93e250739d38"
        const val ID_P1_JP = "5864af73-ddd9-4dcd-a5e7-2fa64a4a6c5a"
        const val ID_P2 = "caf3dcea-a286-493e-a7bb-0072c2cbdc26"
        const val ID_MOTHRA = "36991475-506f-4b27-b3e1-f90f4374df75"
        const val ID_ANGEL = "d7b4a30e-29a3-4d4b-ab6a-dcdd66fc01e8"
        const val ID_GENJINTCH = "26aef5d0-ed06-4c3e-be88-cfbd62da37b3"
        const val ID_MORINO = "3a513c02-f598-419e-bd5a-2ff0f6a23f98"
        const val ID_UMINO = "099fee90-a419-4595-8618-694806fb1721"
        const val ID_YASASHII = "fbdd6952-910b-41fc-b93d-55315ed4aa14"
        const val ID_TAMAOTCH = "c0000002-e0c6-4a02-9002-7a0a07c40002"
        const val ID_DEVILGOTCHI = "c0000003-dev1-4a03-9003-000000000003"
        const val ID_MONSTER = "c0600001-3057-4f01-a001-000000000001"
        const val ID_SANTACLAUTCH = "c0000001-e0c6-4a01-9001-5a47a0000001"
        const val ID_V3_US = "cde2b25c-26ab-4255-af68-8c860d61e17d"
        const val ID_V3_EU = "89825286-9f23-4eb8-94c8-8eac22461378"
        const val ID_URATAMA = "89fe2277-319d-41a1-b7c7-b568a8e64727"
        const val ID_PLUS_COLOR = "c0100001-51c3-4a01-9001-000000000001"
        const val ID_HEXAGONTCHI = "c0100002-51c3-4a02-9002-000000000002"
        const val ID_ID = "c0100003-51c3-4a03-9003-000000000003"
        const val ID_ID_MELODY = "c0100004-51c3-4a04-9004-000000000004"
        const val ID_TAMAGO = "c0400001-6502-4d01-a001-000000000001"
        const val ID_IDL = "c0100005-51c3-4a05-9005-000000000005"
        const val ID_PS = "c0100006-51c3-4a06-9006-000000000006"
        const val ID_FRIENDS = "c0400002-6502-4d02-a002-000000000002"
        const val ID_4U = "c0100007-51c3-4a07-9007-000000000007"
        const val ID_4U_PLUS = "c0100008-51c3-4a08-9008-000000000008"
        const val ID_MIX = "c0100009-51c3-4a09-9009-000000000009"
        const val ID_MINI_2017 = "b72ad273-191f-4dec-893c-ef9f7ca14679"
        const val ID_ON_MEETS = "c0200001-926a-4b01-a001-000000000001"
        const val ID_PIX = "c0300002-c3a0-4c02-b002-000000000002"
        const val ID_SMART = "c0500001-0502-4e01-a001-000000000001"
        const val ID_PARADISE = "c0300001-c3a0-4c01-b001-000000000001"
        const val ID_PARADISE_MYLAB = "c0300003-c3a0-4c03-b003-000000000003"

        // Digimon Classic & Color IDs
        const val ID_DIGIMON_V1_JA = "cb3dff80-38c4-40c2-9132-87e16da202b1"
        const val ID_DIGIMON_V1_JB = "71872598-4762-488e-aea0-300b22861333"
        const val ID_DIGIMON_V1_ES = "f2875365-d5e8-499b-8267-a25a505b04bb"
        const val ID_DIGIMON_V2_J = "afcccb86-1210-4526-be21-40d4f248717f"
        const val ID_DIGIMON_V3_J = "b1b9c7c7-c2fb-4a99-8756-d8788f4b7972"
        const val ID_DIGIMON_V4_J = "39848e41-839f-4d86-838e-6bb2c8680fa0"
        const val ID_DIGIMON_COLOR = "c0700001-d3c0-4a01-b001-000000000001"
        const val ID_DIGIMON_PENC = "c0700002-d3c0-4a02-b002-000000000002"

        private val ALL_DIGIMON_COLOR_IDS: List<String> = listOf(
            ID_DIGIMON_COLOR,
            "${ID_DIGIMON_COLOR}__v1_en",
            "${ID_DIGIMON_COLOR}__v2_jp",
            "${ID_DIGIMON_COLOR}__v2_en",
            "${ID_DIGIMON_COLOR}__v3_jp",
            "${ID_DIGIMON_COLOR}__v3_en",
            "${ID_DIGIMON_COLOR}__v4_jp",
            "${ID_DIGIMON_COLOR}__v4_en",
            "${ID_DIGIMON_COLOR}__v5_jp",
            "${ID_DIGIMON_COLOR}__v5_en",
            "${ID_DIGIMON_COLOR}__mh_jp",
            "${ID_DIGIMON_COLOR}__mh_en",
            "${ID_DIGIMON_COLOR}__godzilla_jp",
            "${ID_DIGIMON_COLOR}__godzilla_en"
        )

        private val ALL_DIGIMON_PENC_IDS: List<String> = listOf(
            ID_DIGIMON_PENC,
            "${ID_DIGIMON_PENC}__v0",
            "${ID_DIGIMON_PENC}__v2",
            "${ID_DIGIMON_PENC}__v3",
            "${ID_DIGIMON_PENC}__v4",
            "${ID_DIGIMON_PENC}__v5",
            "${ID_DIGIMON_PENC}__v6",
            "${ID_DIGIMON_PENC}__v7",
            "${ID_DIGIMON_PENC}__v8",
            "${ID_DIGIMON_PENC}__v9",
            "${ID_DIGIMON_PENC}__godzilla"
        )

        private val SHELL_DEFAULTS: Map<String, ShellDefaultSpec> = mapOf(
            ID_P1_EN to ShellDefaultSpec("White/Black"),
            ID_P1_JP to ShellDefaultSpec("White/Black"),
            ID_P2 to ShellDefaultSpec("White", "shells/P2White.svg"),
            ID_ANGEL to ShellDefaultSpec("White", "shells/AngelWhite.svg"),
            ID_TAMAOTCH to ShellDefaultSpec("TamaOtch Classic", "shells/Tamaotch.svg"),
            ID_DEVILGOTCHI to ShellDefaultSpec("Black", "shells/Tamagotchi_Devilgotch_Black.svg"),
            ID_MONSTER to ShellDefaultSpec("Black", "shells/Tamagotchi_Devilgotch_Black.svg"),
            ID_SANTACLAUTCH to ShellDefaultSpec("Red", "shells/Santaclautch_Red.svg"),
            ID_V3_EU to ShellDefaultSpec("Blue Surf"),
            ID_V3_US to ShellDefaultSpec("Blue Surf"),
            ID_URATAMA to ShellDefaultSpec("Frog"),
            ID_PLUS_COLOR to ShellDefaultSpec("White", "shells/TMGC_PlusColor_White.svg"),
            ID_HEXAGONTCHI to ShellDefaultSpec("Hexagontchi Red", "shells/HexagontchiRed.svg"),
            ID_ID to ShellDefaultSpec("Green"),
            ID_ID_MELODY to ShellDefaultSpec("Melody"),
            ID_TAMAGO to ShellDefaultSpec("White", "shells/Tama-Go_White.svg"),
            ID_IDL to ShellDefaultSpec("Green"),
            ID_PS to ShellDefaultSpec("Green"),
            ID_FRIENDS to ShellDefaultSpec("Pink Heart Leopard", "shells/Tamagotchi_Friends_PinkHeartLeopard.svg"),
            ID_4U to ShellDefaultSpec("Blue", "shells/Tamagotchi_4U_Blue.svg"),
            ID_4U_PLUS to ShellDefaultSpec("Lime Green", "shells/Tamagotchi_4U_Plus_LimeGreen.svg"),
            ID_MIX to ShellDefaultSpec("Dream Pink", "shells/m!xDreamPink.svg"),
            ID_ON_MEETS to ShellDefaultSpec("Meets Magical Pink", "shells/Tamagotchi_Meets_Magical_Pink.svg"),
            ID_PIX to ShellDefaultSpec("Floral Pink", "shells/Tamagotchi_Pix_Floral_Pink.svg"),
            ID_SMART to ShellDefaultSpec("Mintblue", "shells/Tamagotchi_Smart_Mintblue.svg"),
            ID_PARADISE to ShellDefaultSpec("Pink Land", "shells/ParadisePinkLand.svg"),
            ID_PARADISE_MYLAB to ShellDefaultSpec("MyLab White", "shells/Tamagotchi_Paradise_MyLab_White.svg"),
            ID_DIGIMON_COLOR to ShellDefaultSpec("Ver.1 Original Brown", "shells/Digimon_Color_Ver1_Brown.svg"),
            ID_DIGIMON_PENC to ShellDefaultSpec("Ver.1 Nature Spirits (Silver Blue)", "shells/Digimon_Pendulum_Color_Ver1_Silver_Blue.svg")
        )

        private val MODEL_GROUPS: Map<String, ModelGroupMeta> = mapOf(
            ID_P1_JP to ModelGroupMeta(ID_P1_EN, "Tamagotchi P1", 101, "Nov 1996", "Japanese"),
            ID_P1_EN to ModelGroupMeta(ID_P1_EN, "Tamagotchi P1", 101, "May 1997", "English (US)"),
            ID_P2 to ModelGroupMeta(ID_P2, "Tamagotchi P2", 103, "1997 (Gen 2)", "English (US)"),
            ID_MOTHRA to ModelGroupMeta(ID_MOTHRA, "Tamagotchi Mothra", 104, "Jul 1997", "Japanese"),
            ID_ANGEL to ModelGroupMeta(ID_ANGEL, "Tamagotchi Angel", 105, "Aug 1997", "Japanese"),
            ID_GENJINTCH to ModelGroupMeta(ID_GENJINTCH, "Tamagotchi Genjintch", 106, "Nov 1997", "Japanese"),
            ID_MORINO to ModelGroupMeta(ID_MORINO, "Tamagotchi Morino", 107, "Feb 1998", "Japanese"),
            ID_UMINO to ModelGroupMeta(ID_UMINO, "Tamagotchi Umino", 108, "Mar 1998", "Japanese"),
            ID_YASASHII to ModelGroupMeta(ID_YASASHII, "Tamagotchi Yasashii", 109, "May 1998", "Japanese"),
            ID_TAMAOTCH to ModelGroupMeta(ID_TAMAOTCH, "Tamagotchi TamaOtch", 110, "May 1998", "Japanese"),
            ID_DEVILGOTCHI to ModelGroupMeta(ID_DEVILGOTCHI, "Devilgotchi", 111, "Sep 1998", "Devilgotchi"),
            ID_MONSTER to ModelGroupMeta(ID_DEVILGOTCHI, "Devilgotchi", 111, "Oct 2005 • Color", "Tamagotchi Monster (Devilgotchi Color)"),
            ID_SANTACLAUTCH to ModelGroupMeta(ID_SANTACLAUTCH, "Santaclautch Tamagotchi", 112, "Nov 1998", "Japanese"),
            ID_V3_US to ModelGroupMeta(ID_V3_EU, "Tamagotchi Connection V3", 113, "Feb 2006", "US"),
            ID_V3_EU to ModelGroupMeta(ID_V3_EU, "Tamagotchi Connection V3", 113, "Feb 2006", "EU"),
            ID_URATAMA to ModelGroupMeta(ID_URATAMA, "Tamagotchi Uratama", 114, "Jul 2006", "Japanese"),
            ID_PLUS_COLOR to ModelGroupMeta(ID_PLUS_COLOR, "Tamagotchi Plus Color", 115, "Nov 2008 • Color", "Japanese"),
            ID_HEXAGONTCHI to ModelGroupMeta(ID_PLUS_COLOR, "Tamagotchi Plus Color", 115, "Jul 2009 • Color", "Hexagontchi (JP)"),
            ID_ID to ModelGroupMeta(ID_ID, "Tamagotchi iD", 117, "Nov 2009 • Color", "Japanese"),
            ID_ID_MELODY to ModelGroupMeta(ID_ID, "Tamagotchi iD", 117, "Jul 2010 • Color", "Lovely / Melody (JP)"),
            ID_TAMAGO to ModelGroupMeta(ID_TAMAGO, "TamaTown Tama-Go", 119, "Aug 2010", "English"),
            ID_IDL to ModelGroupMeta(ID_IDL, "Tamagotchi iD L", 120, "Mar 2011 • Color", "Japanese"),
            ID_PS to ModelGroupMeta(ID_PS, "Tamagotchi P's", 121, "Nov 2012 • Color", "Japanese"),
            ID_FRIENDS to ModelGroupMeta(ID_FRIENDS, "Tamagotchi Friends", 122, "Dec 2013", "Standard"),
            ID_4U to ModelGroupMeta(ID_4U, "Tamagotchi 4U", 123, "Sep 2014 • Color", "Japanese"),
            ID_4U_PLUS to ModelGroupMeta(ID_4U_PLUS, "Tamagotchi 4U+", 124, "Jul 2015 • Color", "Japanese"),
            ID_MIX to ModelGroupMeta(ID_MIX, "Tamagotchi M!x", 125, "Jul 2016 • Color", "Dream V1 (JP)"),
            ID_MINI_2017 to ModelGroupMeta(ID_MINI_2017, "Tamagotchi Mini 2017", 126, "Oct 2017", "Standard"),
            ID_ON_MEETS to ModelGroupMeta(ID_ON_MEETS, "Tamagotchi ON / Meets / Some", 127, "Nov 2018 • Color", "Magic Meets (JP)"),
            ID_PIX to ModelGroupMeta(ID_PIX, "Tamagotchi Pix", 128, "Dec 2021 • Color", "Wave 2"),
            ID_SMART to ModelGroupMeta(ID_SMART, "Tamagotchi Smart", 129, "Nov 2021 • Color", "Japanese"),
            ID_PARADISE to ModelGroupMeta(ID_PARADISE, "Tamagotchi Paradise", 130, "Jul 2025 • Color", "Land"),
            ID_PARADISE_MYLAB to ModelGroupMeta(ID_PARADISE, "Tamagotchi Paradise", 130, "Jul 2025 • Color", "MyLab"),
            // Digimon models (grouped into tiles matching Tamagotchi layout!)
            ID_DIGIMON_V1_JA to ModelGroupMeta(ID_DIGIMON_V1_JA, "Digimon V1", 201, "Jun 1997", "Ver.1 (JP Rev A)"),
            ID_DIGIMON_V1_JB to ModelGroupMeta(ID_DIGIMON_V1_JA, "Digimon V1", 201, "Jun 1997", "Ver.1 (JP Rev B)"),
            ID_DIGIMON_V1_ES to ModelGroupMeta(ID_DIGIMON_V1_JA, "Digimon V1", 201, "Dec 1997", "Ver.1 (ES / EU)"),
            ID_DIGIMON_V2_J to ModelGroupMeta(ID_DIGIMON_V2_J, "Digimon V2", 204, "Dec 1997", "Ver.2 (JP)"),
            ID_DIGIMON_V3_J to ModelGroupMeta(ID_DIGIMON_V3_J, "Digimon V3", 205, "Mar 1998", "Ver.3 (JP)"),
            ID_DIGIMON_V4_J to ModelGroupMeta(ID_DIGIMON_V4_J, "Digimon V4", 206, "May 1998", "Ver.4 (JP)"),
            ID_DIGIMON_COLOR to ModelGroupMeta(ID_DIGIMON_COLOR, "Digimon Color", 209, "Feb 2023 • Color", "Ver.1 (JP)"),
            ID_DIGIMON_PENC to ModelGroupMeta(ID_DIGIMON_PENC, "Digimon Pendulum Color", 210, "Feb 2024 • Color", "Ver.1 Nature Spirits")
        )

        private val BUILTIN_VARIANTS: List<BuiltinVariantSpec> = listOf(
            // Tamagotchi P1 patched & custom Card Match game editions
            BuiltinVariantSpec(
                "${ID_P1_JP}__oyajitchi_en", ID_P1_JP, ID_P1_EN, "Tamagotchi P1",
                "Oyajitchi (EN Patch)", 101, "Nov 1996", "White/Black",
                romAliases = listOf("p1-en-jp-oyajitchi-patched.bin")
            ),
            BuiltinVariantSpec(
                "${ID_P1_EN}__bill_grave", ID_P1_EN, ID_P1_EN, "Tamagotchi P1",
                "Bill & JP Grave Restored (EN)", 101, "May 1997", "White/Black",
                romAliases = listOf("p1-en-us-bill-patched.bin")
            ),
            BuiltinVariantSpec(
                "${ID_P1_JP}__cardmatch_jp", ID_P1_JP, ID_P1_EN, "Tamagotchi P1",
                "Card Match Game (JP)", 101, "Nov 1996", "White/Black",
                romAliases = listOf("p1jpcardmatch.bin")
            ),
            BuiltinVariantSpec(
                "${ID_P1_JP}__cardmatch_en", ID_P1_JP, ID_P1_EN, "Tamagotchi P1",
                "Card Match Game (EN Patch)", 101, "Nov 1996", "White/Black",
                romAliases = listOf("p1-en-jp-cardmatch.bin")
            ),
            BuiltinVariantSpec(
                "${ID_P1_EN}__cardmatch_grave_en", ID_P1_EN, ID_P1_EN, "Tamagotchi P1",
                "Card Match & JP Grave (EN)", 101, "May 1997", "White/Black",
                romAliases = listOf("p1-en-restored grave-cardmatch.bin")
            ),

            // Tamagotchi P2 JP, V1/V2 English patches, and custom Slots game editions
            BuiltinVariantSpec(
                "${ID_P2}__jp", ID_P2, ID_P2, "Tamagotchi P2",
                "Japanese", 103, "1997 (Gen 2)", "White", "shells/P2White.svg",
                romAliases = listOf("p2jp.bin")
            ),
            BuiltinVariantSpec(
                "${ID_P2}__v1_en_patch", ID_P2, ID_P2, "Tamagotchi P2",
                "V1 Japanese (EN Patch)", 103, "1997 (Gen 2)", "White", "shells/P2White.svg",
                romAliases = listOf("p2-v1-en-jp-patched.bin")
            ),
            BuiltinVariantSpec(
                "${ID_P2}__v2_en_patch", ID_P2, ID_P2, "Tamagotchi P2",
                "V2 Japanese (EN Patch)", 103, "1997 (Gen 2)", "White", "shells/P2White.svg",
                romAliases = listOf("p2-v2-en-jp-patched.bin")
            ),
            BuiltinVariantSpec(
                "${ID_P2}__v1_slots_jp", ID_P2, ID_P2, "Tamagotchi P2",
                "V1 Slots Game (JP)", 103, "1997 (Gen 2)", "White", "shells/P2White.svg",
                romAliases = listOf("p2v1jpslots.bin")
            ),
            BuiltinVariantSpec(
                "${ID_P2}__v1_slots_en", ID_P2, ID_P2, "Tamagotchi P2",
                "V1 Slots Game (EN Patch)", 103, "1997 (Gen 2)", "White", "shells/P2White.svg",
                romAliases = listOf("p2-v1-en-jp-slots.bin")
            ),
            BuiltinVariantSpec(
                "${ID_P2}__v2_slots_jp", ID_P2, ID_P2, "Tamagotchi P2",
                "V2 Slots Game (JP)", 103, "1997 (Gen 2)", "White", "shells/P2White.svg",
                romAliases = listOf("p2v2jpslots.bin")
            ),
            BuiltinVariantSpec(
                "${ID_P2}__v2_slots_en", ID_P2, ID_P2, "Tamagotchi P2",
                "V2 Slots Game (EN Patch)", 103, "1997 (Gen 2)", "White", "shells/P2White.svg",
                romAliases = listOf("p2-v2-en-jp-slots.bin")
            ),

            // English-patched vintage Japanese-exclusive ROMs (Mothra, Angel, Genjintch, Morino, Umino, TamaOtch, Santaclautch)
            BuiltinVariantSpec(
                "${ID_MOTHRA}__en", ID_MOTHRA, ID_MOTHRA, "Tamagotchi Mothra",
                "English Patch", 104, "Jul 1997",
                romAliases = listOf("mothraen.bin")
            ),
            BuiltinVariantSpec(
                "${ID_ANGEL}__en", ID_ANGEL, ID_ANGEL, "Tamagotchi Angel",
                "English Patch", 105, "Aug 1997", "White", "shells/AngelWhite.svg",
                romAliases = listOf("angelen.bin")
            ),
            BuiltinVariantSpec(
                "${ID_GENJINTCH}__en", ID_GENJINTCH, ID_GENJINTCH, "Tamagotchi Genjintch",
                "English Patch", 106, "Nov 1997",
                romAliases = listOf("genjintchen.bin")
            ),
            BuiltinVariantSpec(
                "${ID_MORINO}__en", ID_MORINO, ID_MORINO, "Tamagotchi Morino",
                "English Patch", 107, "Feb 1998",
                romAliases = listOf("morinoen.bin")
            ),
            BuiltinVariantSpec(
                "${ID_UMINO}__en", ID_UMINO, ID_UMINO, "Tamagotchi Umino",
                "English Patch", 108, "Mar 1998",
                romAliases = listOf("uminoen.bin")
            ),
            BuiltinVariantSpec(
                "${ID_YASASHII}__en", ID_YASASHII, ID_YASASHII, "Tamagotchi Yasashii",
                "Yasashii English Patched", 109, "May 1998",
                romAliases = listOf("yasashiien.bin", "yasashii_en.bin", "yasashii-en.bin", "tamagotchiyasashiien.bin")
            ),
            BuiltinVariantSpec(
                "${ID_TAMAOTCH}__en", ID_TAMAOTCH, ID_TAMAOTCH, "Tamagotchi TamaOtch",
                "English Patch", 110, "May 1998", "TamaOtch Classic", "shells/Tamaotch.svg",
                romAliases = listOf("tamaotchen.bin")
            ),
            BuiltinVariantSpec(
                "${ID_SANTACLAUTCH}__en", ID_SANTACLAUTCH, ID_SANTACLAUTCH, "Santaclautch Tamagotchi",
                "English Patch", 112, "Nov 1998", "Red", "shells/Santaclautch_Red.svg",
                romAliases = listOf("santaclautchien.bin", "santaclautchen.bin")
            ),

            // Plus Color: Japanese (base), English, Hexagontchi (JP, base), Hexagontchi (EN)
            BuiltinVariantSpec(
                "${ID_PLUS_COLOR}__en", ID_PLUS_COLOR, ID_PLUS_COLOR, "Tamagotchi Plus Color",
                "English", 115, "Nov 2008 • Color", "White", "shells/TMGC_PlusColor_White.svg", "plus-color",
                listOf("pluscoloren.bin", "pluscoloren-tamagotchicenter.bin", "plus-color-en.bin", "plus_color_en.bin", "tamagotchipluscolor_en.bin")
            ),
            BuiltinVariantSpec(
                "${ID_HEXAGONTCHI}__en", ID_HEXAGONTCHI, ID_PLUS_COLOR, "Tamagotchi Plus Color",
                "Hexagontchi (EN)", 115, "Jul 2009 • Color", "Hexagontchi White", "shells/HexagontchiWhite.svg", "plus-color-hexa",
                listOf("hexagontchi_en.bin", "hexagontchien.bin", "pluscolorhexagonen-tamagotchicenter.bin", "plus-color-hexa-en.bin", "pluscolorhexagonen.bin")
            ),

            // iD: Japanese (base), English, Lovely/Melody (JP, base), Lovely/Melody (EN)
            BuiltinVariantSpec(
                "${ID_ID}__en", ID_ID, ID_ID, "Tamagotchi iD",
                "English", 117, "Nov 2009 • Color", "Green", null, "id",
                listOf("tamagotchiid_en.bin", "id_en.bin", "iden.bin")
            ),
            BuiltinVariantSpec(
                "${ID_ID_MELODY}__en", ID_ID_MELODY, ID_ID, "Tamagotchi iD",
                "Lovely / Melody (EN)", 117, "Jul 2010 • Color", "Melody", null, "id-melody",
                listOf("id_melody_en.bin", "lovelymelody_en.bin")
            ),

            // iD L: Japanese (base), English, 15th Anniversary (JP/EN), Princess Spacy
            BuiltinVariantSpec(
                "${ID_IDL}__en", ID_IDL, ID_IDL, "Tamagotchi iD L",
                "English", 120, "Mar 2011 • Color", "Green", null, "idl",
                listOf("idlen.bin", "tamagotchiidl_en.bin", "idl_en.bin", "id_l_en.bin", "idle.bin")
            ),
            BuiltinVariantSpec(
                "${ID_IDL}__15th_jp", ID_IDL, ID_IDL, "Tamagotchi iD L",
                "15th Anniversary (JP)", 120, "Nov 2011 • Color", "15th Royal Purple",
                "shells/Tamagotchi_iD_L_15th_RoyalPurple.svg", "idl",
                listOf("idl_15th.bin", "idl_15th_jp.bin", "tamagotchiidl15th.bin", "idl15th.bin")
            ),
            BuiltinVariantSpec(
                "${ID_IDL}__15th_en", ID_IDL, ID_IDL, "Tamagotchi iD L",
                "15th Anniversary (EN)", 120, "Nov 2011 • Color", "15th Royal Purple",
                "shells/Tamagotchi_iD_L_15th_RoyalPurple.svg", "idl",
                listOf("idl_15th_en.bin", "tamagotchiidl15th_en.bin")
            ),
            BuiltinVariantSpec(
                "${ID_IDL}__princess_spacy", ID_IDL, ID_IDL, "Tamagotchi iD L",
                "Princess Spacy", 120, "Mar 2012 • Color", "Princess Spacy",
                "shells/Tamagotchi_iD_L_PrincessSpacy.svg", "idl",
                listOf("idlprincessspacey.bin", "idl_princess_spacy.bin", "princessspacy.bin")
            ),

            // P's, 4U, 4U+ English variants
            BuiltinVariantSpec(
                "${ID_PS}__en", ID_PS, ID_PS, "Tamagotchi P's",
                "English", 121, "Nov 2012 • Color", "Green", null, "ps",
                listOf("tamagotchips_en.bin", "ps_en.bin", "psen.bin")
            ),
            BuiltinVariantSpec(
                "${ID_4U}__en", ID_4U, ID_4U, "Tamagotchi 4U",
                "English", 123, "Sep 2014 • Color", "Blue", "shells/Tamagotchi_4U_Blue.svg", "4u-plain",
                listOf("tamagotchi4u_en.bin", "4u_en.bin", "4uen.bin")
            ),
            BuiltinVariantSpec(
                "${ID_4U_PLUS}__en", ID_4U_PLUS, ID_4U_PLUS, "Tamagotchi 4U+",
                "English", 124, "Jul 2015 • Color", "Lime Green", "shells/Tamagotchi_4U_Plus_LimeGreen.svg", "4u",
                listOf("tamagotchi4uplus_en.bin", "4uplus_en.bin", "4u+en.bin")
            ),

            // Tamagotchi M!x: Dream V1 (base), Dream V2, Spacey, Melody, Sanrio, Gift Version, 20th Anniversary Ver.
            BuiltinVariantSpec("${ID_MIX}__dream_v2", ID_MIX, ID_MIX, "Tamagotchi M!x", "Dream V2 (JP)", 125, "Jul 2017 • Color", "Dream Blue", "shells/m!xDreamBlue.svg", "mix", listOf("m!xdreamv2jp.bin", "mix_dream_v2.bin")),
            BuiltinVariantSpec("${ID_MIX}__spacey", ID_MIX, ID_MIX, "Tamagotchi M!x", "Spacey (JP)", 125, "Jul 2016 • Color", "Spacey Blue", "shells/m!xSpaceyBlue.svg", "mix", listOf("m!xspaceyjp.bin", "mix_spacey.bin")),
            BuiltinVariantSpec("${ID_MIX}__melody", ID_MIX, ID_MIX, "Tamagotchi M!x", "Melody (JP)", 125, "Jul 2016 • Color", "Melody Pink", "shells/m!xMelodyPink.svg", "mix", listOf("m!xmelodyjp.bin", "mix_melody.bin")),
            BuiltinVariantSpec("${ID_MIX}__sanrio", ID_MIX, ID_MIX, "Tamagotchi M!x", "Sanrio (JP)", 125, "Apr 2017 • Color", "Sanrio", "shells/m!xSanrio.svg", "mix", listOf("m!xsanriojp.bin", "mix_sanrio.bin")),
            BuiltinVariantSpec("${ID_MIX}__gift", ID_MIX, ID_MIX, "Tamagotchi M!x", "Gift Version (JP)", 125, "Nov 2017 • Color", "20th Gift", "shells/m!x20thGift.svg", "mix", listOf("m!xgiftjp.bin", "mix_gift.bin")),
            BuiltinVariantSpec("${ID_MIX}__20th", ID_MIX, ID_MIX, "Tamagotchi M!x", "20th Anniversary Ver.", 125, "Nov 2016 • Color", "20th Royal White", "shells/m!x20thRoyalWhite.svg", "mix", listOf("m!x20thjp.bin", "mix_20th.bin")),

            // Official English Tamagotchi ON editions (Magic ON, Fairy ON, Wonder Garden ON)
            // + Japanese & English-Patched Tamagotchi Meets editions + Korean Tamagotchi Some (Magic / Fairy)
            BuiltinVariantSpec("${ID_ON_MEETS}__magic_en", ID_ON_MEETS, ID_ON_MEETS, "Tamagotchi ON / Meets / Some", "Magic ON (EN)", 127, "Jul 2019 • Color", "Magic White", "shells/Tamagotchi_ON_MagicWhite.svg", "on_meets", listOf("onmagicen.bin", "on_magic.bin")),
            BuiltinVariantSpec("${ID_ON_MEETS}__fairy_en", ID_ON_MEETS, ID_ON_MEETS, "Tamagotchi ON / Meets / Some", "Fairy ON (EN)", 127, "Jul 2019 • Color", "Fairy Blue", "shells/Tamagotchi_ON_FairyBlue.svg", "on_meets", listOf("onfairyen.bin", "on_fairy.bin")),
            BuiltinVariantSpec("${ID_ON_MEETS}__wondergarden_en", ID_ON_MEETS, ID_ON_MEETS, "Tamagotchi ON / Meets / Some", "Wonder Garden ON (EN)", 127, "Jul 2020 • Color", "Wonder Garden Lavender", "shells/Tamagotchi_ON_WonderGardenLavender.svg", "on_meets", listOf("onwondergardenen.bin", "on_wondergarden.bin", "wondergarden.bin")),
            BuiltinVariantSpec("${ID_ON_MEETS}__magic_meets_en", ID_ON_MEETS, ID_ON_MEETS, "Tamagotchi ON / Meets / Some", "Magic Meets (EN Patch)", 127, "Nov 2018 • Color", "Meets Magical Pink", "shells/Tamagotchi_Meets_Magical_Pink.svg", "on_meets", listOf("meetsmagicen-patched.bin", "meetsmagicen.bin", "meets_magic_en.bin")),
            BuiltinVariantSpec("${ID_ON_MEETS}__fairy_jp", ID_ON_MEETS, ID_ON_MEETS, "Tamagotchi ON / Meets / Some", "Fairy Meets (JP)", 127, "Nov 2018 • Color", "Meets Fairy Yellow", "shells/Tamagotchi_Meets_Fairy_Yellow.svg", "on_meets", listOf("meetsfairyjp.bin", "meets_fairy.bin", "meets_fairy_jp.bin")),
            BuiltinVariantSpec("${ID_ON_MEETS}__fairy_meets_en", ID_ON_MEETS, ID_ON_MEETS, "Tamagotchi ON / Meets / Some", "Fairy Meets (EN Patch)", 127, "Nov 2018 • Color", "Meets Fairy Yellow", "shells/Tamagotchi_Meets_Fairy_Yellow.svg", "on_meets", listOf("meetsfairyen-patched.bin", "meetsfairyen.bin", "meets_fairy_en.bin")),
            BuiltinVariantSpec("${ID_ON_MEETS}__fantasy_jp", ID_ON_MEETS, ID_ON_MEETS, "Tamagotchi ON / Meets / Some", "Fantasy Meets (JP)", 127, "Jul 2019 • Color", "Meets Fantasy Purple", "shells/Tamagotchi_Meets_Fantasy_Purple.svg", "on_meets", listOf("meetsfantasyjp.bin", "meets_fantasy.bin", "meets_fantasy_jp.bin")),
            BuiltinVariantSpec("${ID_ON_MEETS}__fantasy_en", ID_ON_MEETS, ID_ON_MEETS, "Tamagotchi ON / Meets / Some", "Fantasy Meets (EN Patch)", 127, "Jul 2019 • Color", "Meets Fantasy Blue", "shells/Tamagotchi_Meets_Fantasy_Blue.svg", "on_meets", listOf("meetsfantasyen-patched.bin", "meetsfantasyenglish.bin", "meets_fantasy_en.bin", "on_fantasy.bin")),
            BuiltinVariantSpec("${ID_ON_MEETS}__pastel_jp", ID_ON_MEETS, ID_ON_MEETS, "Tamagotchi ON / Meets / Some", "Pastel Meets (JP)", 127, "Mar 2019 • Color", "Meets Pastel White", "shells/Tamagotchi_Meets_Pastel_White.svg", "on_meets", listOf("meetspasteljp.bin", "meets_pastel.bin", "meets_pastel_jp.bin")),
            BuiltinVariantSpec("${ID_ON_MEETS}__pastel_en", ID_ON_MEETS, ID_ON_MEETS, "Tamagotchi ON / Meets / Some", "Pastel Meets (EN Patch)", 127, "Mar 2019 • Color", "Meets Pastel Purple", "shells/Tamagotchi_Meets_Pastel_Purple.svg", "on_meets", listOf("meetspastelen-patched.bin", "meetspastelen.bin", "meets_pastel_en.bin", "on_pastel.bin")),
            BuiltinVariantSpec("${ID_ON_MEETS}__sanrio_jp", ID_ON_MEETS, ID_ON_MEETS, "Tamagotchi ON / Meets / Some", "Sanrio Meets (JP)", 127, "Jun 2019 • Color", "Fairy Pink", "shells/Tamagotchi_ON_FairyPink.svg", "on_meets", listOf("meetssanriojp.bin", "meets_sanrio.bin", "meets_sanrio_jp.bin")),
            BuiltinVariantSpec("${ID_ON_MEETS}__sanrio_en", ID_ON_MEETS, ID_ON_MEETS, "Tamagotchi ON / Meets / Some", "Sanrio Meets (EN Patch)", 127, "Jun 2019 • Color", "Fairy Pink", "shells/Tamagotchi_ON_FairyPink.svg", "on_meets", listOf("meetssanrioen-patched.bin", "meetssanrioen.bin", "meets_sanrio_en.bin", "on_sanrio.bin")),
            BuiltinVariantSpec("${ID_ON_MEETS}__sweets_jp", ID_ON_MEETS, ID_ON_MEETS, "Tamagotchi ON / Meets / Some", "Sweets Meets (JP)", 127, "Nov 2019 • Color", "Meets Sweets White", "shells/Tamagotchi_Meets_Sweets_White.svg", "on_meets", listOf("meetssweetsjp.bin", "meets_sweets.bin", "meets_sweets_jp.bin")),
            BuiltinVariantSpec("${ID_ON_MEETS}__sweets_en", ID_ON_MEETS, ID_ON_MEETS, "Tamagotchi ON / Meets / Some", "Sweets Meets (EN Patch)", 127, "Nov 2019 • Color", "Meets Sweets Pink", "shells/Tamagotchi_Meets_Sweets_Pink.svg", "on_meets", listOf("meetssweetsen-patched.bin", "meetssweetsen.bin", "meets_sweets_en.bin", "on_sweets.bin")),
            BuiltinVariantSpec("${ID_ON_MEETS}__some_fairy", ID_ON_MEETS, ID_ON_MEETS, "Tamagotchi ON / Meets / Some", "Some Fairy (KR)", 127, "Nov 2019 • Color", "Some Fairy Pink", "shells/Tamagotchi_Some_Fairy_Pink.svg", "on_meets", listOf("somefairy.bin", "somefairykr.bin", "some_fairy.bin", "some_fairy_kr.bin", "tamagotchisomefairy.bin")),
            BuiltinVariantSpec("${ID_ON_MEETS}__some_magic", ID_ON_MEETS, ID_ON_MEETS, "Tamagotchi ON / Meets / Some", "Some Magic (KR)", 127, "Nov 2019 • Color", "Some Magic White", "shells/Tamagotchi_Some_Magic_White.svg", "on_meets", listOf("somemagic.bin", "somemagickr.bin", "some_magic.bin", "some_magic_kr.bin", "tamagotchisomemagic.bin")),

            // Tamagotchi Pix: Wave 2 (base — Wave 1 removed), Party
            BuiltinVariantSpec("${ID_PIX}__party", ID_PIX, ID_PIX, "Tamagotchi Pix", "Party", 128, "Jun 2022 • Color", "Party Balloons", "shells/Tamagotchi_Pix_Party_Balloons.svg", "pix", listOf("pixparty.bin", "pix_party.bin")),

            // Tamagotchi Smart: Japanese (base), English Patch, NiziU Ver.
            BuiltinVariantSpec("${ID_SMART}__en", ID_SMART, ID_SMART, "Tamagotchi Smart", "English Patch", 129, "Nov 2021 • Color", "Mintblue", "shells/Tamagotchi_Smart_Mintblue.svg", "smart", listOf("smarten-patched.bin", "smarten.bin", "smart_en.bin")),
            BuiltinVariantSpec("${ID_SMART}__niziu", ID_SMART, ID_SMART, "Tamagotchi Smart", "NiziU Ver.", 129, "Nov 2021 • Color", "NiziU", "shells/Tamagotchi_Smart_NiziU.svg", "smart", listOf("smartniziu.bin", "smart_niziu.bin")),

            // Paradise: Land (base), Water, Sky, Jade Forest, Tropical, Glacier, Neon Planets (+ MyLab base entry)
            BuiltinVariantSpec("${ID_PARADISE}__water", ID_PARADISE, ID_PARADISE, "Tamagotchi Paradise", "Water", 130, "Jul 2025 • Color", "Blue Water", "shells/ParadiseBlueWater.svg", "paradise", listOf("paradisewater.bin", "paradise_water.bin", "tamagotchiparadise_water.bin")),
            BuiltinVariantSpec("${ID_PARADISE}__sky", ID_PARADISE, ID_PARADISE, "Tamagotchi Paradise", "Sky", 130, "Jul 2025 • Color", "Purple Sky", "shells/ParadisePurpleSky.svg", "paradise", listOf("paradisesky.bin", "paradise_sky.bin", "tamagotchiparadise_sky.bin")),
            BuiltinVariantSpec("${ID_PARADISE}__jade_forest", ID_PARADISE, ID_PARADISE, "Tamagotchi Paradise", "Jade Forest", 130, "Jul 2025 • Color", "Jade Forest", "shells/ParadiseJadeForest.svg", "paradise", listOf("paradisejadeforest.bin", "paradise_jade_forest.bin", "paradise_jadeforest.bin")),
            BuiltinVariantSpec("${ID_PARADISE}__tropical", ID_PARADISE, ID_PARADISE, "Tamagotchi Paradise", "Tropical", 130, "Jul 2025 • Color", "Orange Tropics", "shells/ParadiseOrangeTropics.svg", "paradise", listOf("paradisetropical.bin", "paradise_tropical.bin")),
            BuiltinVariantSpec("${ID_PARADISE}__glacier", ID_PARADISE, ID_PARADISE, "Tamagotchi Paradise", "Glacier", 130, "Jul 2025 • Color", "White Glacier", "shells/ParadiseWhiteGalcier.svg", "paradise", listOf("paradiseglacier.bin", "paradise_glacier.bin")),
            BuiltinVariantSpec("${ID_PARADISE}__neon_planets", ID_PARADISE, ID_PARADISE, "Tamagotchi Paradise", "Neon Planets", 130, "Jul 2025 • Color", "Neon Planets", "shells/ParadiseNeonPlanets.svg", "paradise", listOf("paradiseneonplanets.bin", "paradise_neon_planets.bin", "paradise_neonplanets.bin")),

            // Digimon Color (V1-V5, Monster Hunter, Godzilla; JP & EN variants)
            BuiltinVariantSpec("${ID_DIGIMON_COLOR}__v1_en", ID_DIGIMON_COLOR, ID_DIGIMON_COLOR, "Digimon Color", "Ver.1 (EN)", 209, "Feb 2023 • Color", "Ver.1 Original Gray", "shells/Digimon_Color_Ver1_Gray.svg", colorDeviceKeyOverride = "dmc", romAliases = listOf("digimoncolorv1en.bin", "dmcv1en.bin", "dmc_v1_en.bin")),
            BuiltinVariantSpec("${ID_DIGIMON_COLOR}__v2_jp", ID_DIGIMON_COLOR, ID_DIGIMON_COLOR, "Digimon Color", "Ver.2 (JP)", 209, "Feb 2023 • Color", "Ver.2 Original Black", "shells/Digimon_Color_Ver2_Black.svg", colorDeviceKeyOverride = "dmc", romAliases = listOf("dmc_v2_base.bin", "digimoncolorv2.bin", "digimoncolorv2jp.bin", "dmcv2.bin", "dmc_v2.bin")),
            BuiltinVariantSpec("${ID_DIGIMON_COLOR}__v2_en", ID_DIGIMON_COLOR, ID_DIGIMON_COLOR, "Digimon Color", "Ver.2 (EN)", 209, "Feb 2023 • Color", "Ver.2 Original White", "shells/Digimon_Color_Ver2_White.svg", colorDeviceKeyOverride = "dmc", romAliases = listOf("digimoncolorv2en.bin", "dmcv2en.bin", "dmc_v2_en.bin")),
            BuiltinVariantSpec("${ID_DIGIMON_COLOR}__v3_jp", ID_DIGIMON_COLOR, ID_DIGIMON_COLOR, "Digimon Color", "Ver.3 (JP)", 209, "Sep 2023 • Color", "Ver.3 Original Purple", "shells/Digimon_Color_Ver3_Purple.svg", colorDeviceKeyOverride = "dmc", romAliases = listOf("dmc_v3_base.bin", "digimoncolorv3.bin", "digimoncolorv3jp.bin", "dmcv3.bin", "dmc_v3.bin")),
            BuiltinVariantSpec("${ID_DIGIMON_COLOR}__v3_en", ID_DIGIMON_COLOR, ID_DIGIMON_COLOR, "Digimon Color", "Ver.3 (EN)", 209, "Sep 2023 • Color", "Ver.3 Original Purple", "shells/Digimon_Color_Ver3_Purple.svg", colorDeviceKeyOverride = "dmc", romAliases = listOf("digimoncolorv3en.bin", "dmcv3en.bin", "dmc_v3_en.bin")),
            BuiltinVariantSpec("${ID_DIGIMON_COLOR}__v4_jp", ID_DIGIMON_COLOR, ID_DIGIMON_COLOR, "Digimon Color", "Ver.4 (JP)", 209, "Sep 2023 • Color", "Ver.4 Original Clear Red", "shells/Digimon_Color_Ver4_Clear_Red.svg", colorDeviceKeyOverride = "dmc", romAliases = listOf("dmc_v4_base.bin", "digimoncolorv4.bin", "digimoncolorv4jp.bin", "dmcv4.bin", "dmc_v4.bin")),
            BuiltinVariantSpec("${ID_DIGIMON_COLOR}__v4_en", ID_DIGIMON_COLOR, ID_DIGIMON_COLOR, "Digimon Color", "Ver.4 (EN)", 209, "Sep 2023 • Color", "Ver.4 Original Clear Red", "shells/Digimon_Color_Ver4_Clear_Red.svg", colorDeviceKeyOverride = "dmc", romAliases = listOf("digimoncolorv4en.bin", "dmcv4en.bin", "dmc_v4_en.bin")),
            BuiltinVariantSpec("${ID_DIGIMON_COLOR}__v5_jp", ID_DIGIMON_COLOR, ID_DIGIMON_COLOR, "Digimon Color", "Ver.5 (JP)", 209, "Sep 2023 • Color", "Ver.5 Original Clear Green", "shells/Digimon_Color_Ver5_Clear_Green.svg", colorDeviceKeyOverride = "dmc", romAliases = listOf("dmc_v5_base.bin", "digimoncolorv5.bin", "digimoncolorv5jp.bin", "dmcv5.bin", "dmc_v5.bin")),
            BuiltinVariantSpec("${ID_DIGIMON_COLOR}__v5_en", ID_DIGIMON_COLOR, ID_DIGIMON_COLOR, "Digimon Color", "Ver.5 (EN)", 209, "Sep 2023 • Color", "Ver.5 Original Clear Green", "shells/Digimon_Color_Ver5_Clear_Green.svg", colorDeviceKeyOverride = "dmc", romAliases = listOf("digimoncolorv5en.bin", "dmcv5en.bin", "dmc_v5_en.bin")),
            BuiltinVariantSpec("${ID_DIGIMON_COLOR}__mh_jp", ID_DIGIMON_COLOR, ID_DIGIMON_COLOR, "Digimon Color", "Monster Hunter (JP)", 209, "Feb 2025 • Color", "Monster Hunter Rathalos", "shells/Digimon_Color_MonsterHunter_Rathalos.svg", colorDeviceKeyOverride = "dmc", romAliases = listOf("dmc_mh.bin", "digimoncolormonsterhunter.bin", "dmcmonsterhunter.bin")),
            BuiltinVariantSpec("${ID_DIGIMON_COLOR}__mh_en", ID_DIGIMON_COLOR, ID_DIGIMON_COLOR, "Digimon Color", "Monster Hunter (EN)", 209, "Feb 2025 • Color", "Monster Hunter Zinogre", "shells/Digimon_Color_MonsterHunter_Zinogre.svg", colorDeviceKeyOverride = "dmc", romAliases = listOf("dmc_monsterhunter_en.bin", "digimoncolormonsterhunteren.bin", "dmcmonsterhunteren.bin", "dmc_mh_en.bin")),
            BuiltinVariantSpec("${ID_DIGIMON_COLOR}__godzilla_jp", ID_DIGIMON_COLOR, ID_DIGIMON_COLOR, "Digimon Color", "Godzilla (JP)", 209, "Aug 2025 • Color", "Godzilla 70th Black", "shells/Digimon_Color_Godzilla_70th_Black.svg", colorDeviceKeyOverride = "dmc", romAliases = listOf("dmc_godzilla.bin", "digimoncolorgodzilla.bin", "dmcgodzilla.bin")),
            BuiltinVariantSpec("${ID_DIGIMON_COLOR}__godzilla_en", ID_DIGIMON_COLOR, ID_DIGIMON_COLOR, "Digimon Color", "Godzilla (EN)", 209, "Aug 2025 • Color", "Godzilla 70th White", "shells/Digimon_Color_Godzilla_70th_White.svg", colorDeviceKeyOverride = "dmc", romAliases = listOf("dmc_godzilla_en.bin", "digimoncolorgodzillaen.bin", "dmcgodzillaen.bin")),

            // Digimon Pendulum Color (V0-V9 & Godzilla)
            BuiltinVariantSpec("${ID_DIGIMON_PENC}__v0", ID_DIGIMON_PENC, ID_DIGIMON_PENC, "Digimon Pendulum Color", "Ver.0 Virus Busters", 210, "Aug 2024 • Color", "Ver.Zero Virus Busters (Pearl White Gold)", "shells/Digimon_Pendulum_Color_VerZero_PearlWhite_Gold.svg", colorDeviceKeyOverride = "penc", romAliases = listOf("penc_0_virusbusters.bin", "pendulumcolorv0.bin", "pencv0.bin", "virusbusters.bin")),
            BuiltinVariantSpec("${ID_DIGIMON_PENC}__v2", ID_DIGIMON_PENC, ID_DIGIMON_PENC, "Digimon Pendulum Color", "Ver.2 Deep Savers", 210, "Feb 2024 • Color", "Ver.2 Deep Savers (Blue Orange)", "shells/Digimon_Pendulum_Color_Ver2_Blue_Orange.svg", colorDeviceKeyOverride = "penc", romAliases = listOf("penc_2_deepsavers.bin", "pendulumcolorv2.bin", "pencv2.bin", "deepsavers.bin")),
            BuiltinVariantSpec("${ID_DIGIMON_PENC}__v3", ID_DIGIMON_PENC, ID_DIGIMON_PENC, "Digimon Pendulum Color", "Ver.3 Nightmare Soldiers", 210, "Feb 2024 • Color", "Ver.3 Nightmare Soldiers (Red Black)", "shells/Digimon_Pendulum_Color_Ver3_Red_Black.svg", colorDeviceKeyOverride = "penc", romAliases = listOf("penc_3_nightmaresoldiers.bin", "pendulumcolorv3.bin", "pencv3.bin", "nightmaresoldiers.bin")),
            BuiltinVariantSpec("${ID_DIGIMON_PENC}__v4", ID_DIGIMON_PENC, ID_DIGIMON_PENC, "Digimon Pendulum Color", "Ver.4 Wind Guardians", 210, "Aug 2024 • Color", "Ver.4 Wind Guardians (Green Brown)", "shells/Digimon_Pendulum_Color_Ver4_Green_Brown.svg", colorDeviceKeyOverride = "penc", romAliases = listOf("penc_4_windguardians.bin", "pendulumcolorv4.bin", "pencv4.bin", "windguardians.bin")),
            BuiltinVariantSpec("${ID_DIGIMON_PENC}__v5", ID_DIGIMON_PENC, ID_DIGIMON_PENC, "Digimon Pendulum Color", "Ver.5 Metal Empire", 210, "Aug 2024 • Color", "Ver.5 Metal Empire (Black Red)", "shells/Digimon_Pendulum_Color_Ver5_Black_Red.svg", colorDeviceKeyOverride = "penc", romAliases = listOf("penc_5_metalempire.bin", "pendulumcolorv5.bin", "pencv5.bin", "metalempire.bin")),
            BuiltinVariantSpec("${ID_DIGIMON_PENC}__v6", ID_DIGIMON_PENC, ID_DIGIMON_PENC, "Digimon Pendulum Color", "Ver.6 Saiyu Warriors", 210, "Aug 2024 • Color", "Cobalt Blue / Cream", "shells/Digimon_Pendulum_Color_CobaltBlue_Cream.svg", colorDeviceKeyOverride = "penc", romAliases = listOf("penc_6_saiyuwarriors.bin", "pendulumcolorv6.bin", "pencv6.bin", "saiyuwarriors.bin")),
            BuiltinVariantSpec("${ID_DIGIMON_PENC}__v7", ID_DIGIMON_PENC, ID_DIGIMON_PENC, "Digimon Pendulum Color", "Ver.7 Toho Braves", 210, "Aug 2024 • Color", "Red / Gold", "shells/Digimon_Pendulum_Color_Red_Gold.svg", colorDeviceKeyOverride = "penc", romAliases = listOf("penc_7_tohobraves.bin", "pendulumcolorv7.bin", "pencv7.bin", "tohobraves.bin")),
            BuiltinVariantSpec("${ID_DIGIMON_PENC}__v8", ID_DIGIMON_PENC, ID_DIGIMON_PENC, "Digimon Pendulum Color", "Ver.8 Celestial Walker", 210, "Feb 2025 • Color", "Mint / Cream", "shells/Digimon_Pendulum_Color_Mint_Cream.svg", colorDeviceKeyOverride = "penc", romAliases = listOf("penc_8_celestialwalker.bin", "pendulumcolorv8.bin", "pencv8.bin", "celestialwalker.bin")),
            BuiltinVariantSpec("${ID_DIGIMON_PENC}__v9", ID_DIGIMON_PENC, ID_DIGIMON_PENC, "Digimon Pendulum Color", "Ver.9 Astral Sentinel", 210, "Feb 2025 • Color", "White / Red", "shells/Digimon_Pendulum_Color_White_Red.svg", colorDeviceKeyOverride = "penc", romAliases = listOf("penc_9_astralsentinel.bin", "pendulumcolorv9.bin", "pencv9.bin", "astralsentinel.bin")),
            BuiltinVariantSpec("${ID_DIGIMON_PENC}__godzilla", ID_DIGIMON_PENC, ID_DIGIMON_PENC, "Digimon Pendulum Color", "Godzilla", 210, "Aug 2025 • Color", "Godzilla 70th Blue", "shells/Digimon_Pendulum_Color_Godzilla_70th_Blue.svg", colorDeviceKeyOverride = "penc", romAliases = listOf("penc_godzilla.bin", "pendulumcolorgodzilla.bin", "pencgodzilla.bin"))
        )

        private val VARIANT_ROM_ALIASES: Map<String, List<String>> =
            BUILTIN_VARIANTS.associate { it.variantId to it.romAliases }

        private val COLOR_ROM_ALIASES: Map<String, List<String>> = mapOf(
            "plus-color" to listOf("tamagotchipluscolor.bin", "pluscolorjp.bin", "plus-color.bin", "plus_color.bin", "pluscolor.bin", "tmgc+c.bin", "tmgc_plus_color.bin"),
            "plus-color-hexa" to listOf("hexagontchi_jp.bin", "hexagontchijp.bin", "tamagotchipluscolorhexagontchi.bin", "plus-color-hexa.bin", "hexagontchi.bin", "hexa.bin"),
            "id" to listOf("tamagotchiid.bin", "idjp.bin", "id.bin", "tamagotchi_id.bin"),
            "id-melody" to listOf("tamagotchiidmelody.bin", "idlovemelo.bin", "id-melody.bin", "id_melody.bin", "idmelody.bin", "lovelymelody.bin"),
            "tamago" to listOf("tamatown-tama-go.bin", "tamagotchitamago.bin", "tamago.bin", "tama-go.bin"),
            "idl" to listOf("tamagotchiidl.bin", "idljp.bin", "idl.bin", "id_l.bin", "tamagotchi_idl.bin", "tamagotchi_id_l.bin"),
            "ps" to listOf("tamagotchips.bin", "psjp.bin", "ps.bin", "tamagotchi_ps.bin", "p's.bin"),
            "friends" to listOf("tamagotchifriends.bin", "friends.bin", "tamagotchi_friends.bin"),
            "4u-plain" to listOf("tamagotchi4u.bin", "4ujp.bin", "4u-plain.bin", "4u.bin", "tamagotchi_4u.bin"),
            "4u" to listOf("tamagotchi4uplus.bin", "4u+jp.bin", "4uplus.bin", "4u+.bin", "4u_plus.bin", "tamagotchi_4u_plus.bin", "tamagotchi_4u+.bin"),
            "mix" to listOf("m!xdreamv1jp.bin", "tamagotchimix.bin", "mix.bin", "mix_dream_v1.bin"),
            "on_meets" to listOf("meetsmagicjp.bin", "tamagotchion.bin", "tamagotchimeets.bin", "on_fairy.bin", "on_magic.bin", "on_wondergarden.bin", "meets_fairy.bin", "meets_magical.bin", "meets_pastel.bin", "meets_sanrio.bin", "meets_sweets.bin", "meets_fantasy.bin"),
            "pix" to listOf("pixwave2.bin", "pix_wave2.bin", "tamagotchipix.bin", "pix.bin"),
            "smart" to listOf("smartjp.bin", "tamagotchismart.bin", "smart.bin"),
            "paradise" to listOf("paradiseland.bin", "tamagotchiparadise.bin", "paradise.bin", "paradise_land.bin", "paradise_water.bin", "paradise_sky.bin", "tamagotchi_paradise.bin"),
            "paradise-mylab" to listOf("paradisemylab.bin", "paradise_mylab.bin", "mylab.bin", "tamagotchiparadisemylab.bin", "my_lab.bin"),
            "monster" to listOf("tamagotchimonster.bin", "monster.bin", "devilgotchicolor.bin"),
            "dmc" to listOf("dmc_v1_base.bin", "digimoncolorv1.bin", "digimoncolorv1jp.bin", "dmcv1.bin", "dmc_v1.bin"),
            "penc" to listOf("penc_1_naturespirits.bin", "pendulumcolorv1.bin", "pencv1.bin", "naturespirits.bin")
        )

        /**
         * Smart filename matcher mapping ROM pack filenames (with flexible normalization across
         * subdirectories, punctuation, and minor naming variations) to Emugotchi gameId(s).
         */
        fun matchArchiveRomFilename(fileName: String): List<String> {
            val base = fileName.substringAfterLast('/').substringAfterLast('\\').trim().lowercase()
            val direct = when (base) {
                // Tamagotchi P1 (JP, US, Oyajitchi EN Patch, Bill & JP Grave, Card Match games)
                "p1jp.bin" -> listOf(ID_P1_JP)
                "p1-en-us.bin", "p1.bin" -> listOf(ID_P1_EN)
                "p1-en-jp-oyajitchi-patched.bin" -> listOf("${ID_P1_JP}__oyajitchi_en")
                "p1-en-us-bill-patched.bin" -> listOf("${ID_P1_EN}__bill_grave")
                "p1jpcardmatch.bin" -> listOf("${ID_P1_JP}__cardmatch_jp")
                "p1-en-jp-cardmatch.bin" -> listOf("${ID_P1_JP}__cardmatch_en")
                "p1-en-restored grave-cardmatch.bin" -> listOf("${ID_P1_EN}__cardmatch_grave_en")

                // Tamagotchi P2 (US, JP, V1/V2 EN Patch, V1/V2 Slots games)
                "p2-en-us.bin" -> listOf(ID_P2)
                "p2jp.bin" -> listOf("${ID_P2}__jp")
                "p2-v1-en-jp-patched.bin" -> listOf("${ID_P2}__v1_en_patch")
                "p2-v2-en-jp-patched.bin" -> listOf("${ID_P2}__v2_en_patch")
                "p2v1jpslots.bin" -> listOf("${ID_P2}__v1_slots_jp")
                "p2-v1-en-jp-slots.bin" -> listOf("${ID_P2}__v1_slots_en")
                "p2v2jpslots.bin" -> listOf("${ID_P2}__v2_slots_jp")
                "p2-v2-en-jp-slots.bin" -> listOf("${ID_P2}__v2_slots_en")

                // Vintage Japanese & English-Patched Exclusives
                "mothrajp.bin" -> listOf(ID_MOTHRA)
                "mothraen.bin" -> listOf("${ID_MOTHRA}__en")
                "angeljp.bin" -> listOf(ID_ANGEL)
                "angelen.bin" -> listOf("${ID_ANGEL}__en")
                "genjintchjp.bin" -> listOf(ID_GENJINTCH)
                "genjintchen.bin" -> listOf("${ID_GENJINTCH}__en")
                "morinojp.bin" -> listOf(ID_MORINO)
                "morinoen.bin" -> listOf("${ID_MORINO}__en")
                "uminojp.bin" -> listOf(ID_UMINO)
                "uminoen.bin" -> listOf("${ID_UMINO}__en")
                "yasashiijp.bin", "yasashii.bin" -> listOf(ID_YASASHII)
                "yasashiien.bin", "yasashii_en.bin", "yasashii-en.bin", "tamagotchiyasashiien.bin" -> listOf("${ID_YASASHII}__en")
                "tamaotchjp.bin" -> listOf(ID_TAMAOTCH)
                "tamaotchen.bin" -> listOf("${ID_TAMAOTCH}__en")
                "devilgotchi.tnx", "devilgotchi.bin", "devilgotch.bin", "tamagotchidevilgotchi.bin", "devil.bin", "devil_r55.bin" -> listOf(ID_DEVILGOTCHI)
                "tamagotchimonster.bin", "monster.bin", "devilgotchicolor.bin" -> listOf(ID_MONSTER)
                "santaclautchijp.bin", "santaclautchjp.bin" -> listOf(ID_SANTACLAUTCH)
                "santaclautchien.bin", "santaclautchen.bin" -> listOf("${ID_SANTACLAUTCH}__en")

                // Connection / Plus / Mini / T7
                "connectionv3en.bin" -> listOf(ID_V3_EU, ID_V3_US)
                "uratamajp.bin" -> listOf(ID_URATAMA)
                "tamagotchimini2017.bin" -> listOf(ID_MINI_2017)
                "tamatown-tama-go.bin" -> listOf(ID_TAMAGO)
                "tamagotchifriends.bin" -> listOf(ID_FRIENDS)

                // Color Series: Plus Color, Hexagontchi (JP & EN), iD, iD L, P's, 4U, 4U+
                "pluscolorjp.bin" -> listOf(ID_PLUS_COLOR)
                "pluscoloren.bin", "pluscoloren-tamagotchicenter.bin" -> listOf("${ID_PLUS_COLOR}__en")
                "hexagontchi_jp.bin", "hexagontchijp.bin", "hexagontchi.bin" -> listOf(ID_HEXAGONTCHI)
                "hexagontchi_en.bin", "hexagontchien.bin", "pluscolorhexagonen.bin", "pluscolorhexagonen-tamagotchicenter.bin" -> listOf("${ID_HEXAGONTCHI}__en")
                "idjp.bin" -> listOf(ID_ID)
                "iden.bin" -> listOf("${ID_ID}__en")
                "idlovemelo.bin" -> listOf(ID_ID_MELODY)
                "idljp.bin" -> listOf(ID_IDL)
                "idlen.bin", "idle.bin" -> listOf("${ID_IDL}__en")
                "idl15th.bin", "idl_15th_jp.bin" -> listOf("${ID_IDL}__15th_jp")
                "idl_15th_en.bin", "idl15then.bin" -> listOf("${ID_IDL}__15th_en")
                "idlprincessspacey.bin" -> listOf("${ID_IDL}__princess_spacy")
                "psjp.bin" -> listOf(ID_PS)
                "psen.bin" -> listOf("${ID_PS}__en")
                "4ujp.bin" -> listOf(ID_4U)
                "4uen.bin" -> listOf("${ID_4U}__en")
                "4u+jp.bin" -> listOf(ID_4U_PLUS)
                "4u+en.bin" -> listOf("${ID_4U_PLUS}__en")

                // Tamagotchi M!x
                "m!xdreamv1jp.bin" -> listOf(ID_MIX)
                "m!xdreamv2jp.bin" -> listOf("${ID_MIX}__dream_v2")
                "m!xspaceyjp.bin" -> listOf("${ID_MIX}__spacey")
                "m!xmelodyjp.bin" -> listOf("${ID_MIX}__melody")
                "m!xsanriojp.bin" -> listOf("${ID_MIX}__sanrio")
                "m!xgiftjp.bin" -> listOf("${ID_MIX}__gift")
                "m!x20thjp.bin" -> listOf("${ID_MIX}__20th")

                // Tamagotchi ON (Official EN), Meets (JP + EN Patch), & Some (KR)
                "meetsmagicjp.bin" -> listOf(ID_ON_MEETS)
                "onmagicen.bin" -> listOf("${ID_ON_MEETS}__magic_en")
                "meetsmagicen-patched.bin", "meetsmagicen.bin" -> listOf("${ID_ON_MEETS}__magic_meets_en")
                "meetsfairyjp.bin" -> listOf("${ID_ON_MEETS}__fairy_jp")
                "onfairyen.bin" -> listOf("${ID_ON_MEETS}__fairy_en")
                "meetsfairyen-patched.bin", "meetsfairyen.bin" -> listOf("${ID_ON_MEETS}__fairy_meets_en")
                "meetsfantasyjp.bin" -> listOf("${ID_ON_MEETS}__fantasy_jp")
                "meetsfantasyen-patched.bin", "meetsfantasyenglish.bin" -> listOf("${ID_ON_MEETS}__fantasy_en")
                "meetspasteljp.bin" -> listOf("${ID_ON_MEETS}__pastel_jp")
                "meetspastelen-patched.bin", "meetspastelen.bin" -> listOf("${ID_ON_MEETS}__pastel_en")
                "meetssanriojp.bin" -> listOf("${ID_ON_MEETS}__sanrio_jp")
                "meetssanrioen-patched.bin", "meetssanrioen.bin" -> listOf("${ID_ON_MEETS}__sanrio_en")
                "meetssweetsjp.bin" -> listOf("${ID_ON_MEETS}__sweets_jp")
                "meetssweetsen-patched.bin", "meetssweetsen.bin" -> listOf("${ID_ON_MEETS}__sweets_en")
                "onwondergardenen.bin" -> listOf("${ID_ON_MEETS}__wondergarden_en")
                "somefairy.bin", "somefairykr.bin", "some_fairy.bin", "some_fairy_kr.bin" -> listOf("${ID_ON_MEETS}__some_fairy")
                "somemagic.bin", "somemagickr.bin", "some_magic.bin", "some_magic_kr.bin" -> listOf("${ID_ON_MEETS}__some_magic")

                // Pix (Wave 2 & Party only), Smart, Paradise (+ MyLab)
                "pixwave2.bin", "pix_wave2.bin" -> listOf(ID_PIX)
                "pixparty.bin", "pix_party.bin" -> listOf("${ID_PIX}__party")
                "smartjp.bin" -> listOf(ID_SMART)
                "smarten-patched.bin", "smarten.bin" -> listOf("${ID_SMART}__en")
                "smartniziu.bin" -> listOf("${ID_SMART}__niziu")
                "paradiseland.bin" -> listOf(ID_PARADISE)
                "paradisewater.bin" -> listOf("${ID_PARADISE}__water")
                "paradisesky.bin" -> listOf("${ID_PARADISE}__sky")
                "paradisejadeforest.bin" -> listOf("${ID_PARADISE}__jade_forest")
                "paradisetropical.bin" -> listOf("${ID_PARADISE}__tropical")
                "paradiseglacier.bin" -> listOf("${ID_PARADISE}__glacier")
                "paradiseneonplanets.bin" -> listOf("${ID_PARADISE}__neon_planets")
                "paradisemylab.bin", "paradise_mylab.bin", "mylab.bin", "my_lab.bin" -> listOf(ID_PARADISE_MYLAB)

                // Classic Digimon V1-V4
                "digimonv1ja.bin", "digimon_v1_ja.bin", "digimonv1.bin" -> listOf(ID_DIGIMON_V1_JA)
                "digimonv1jb.bin", "digimon_v1_jb.bin" -> listOf(ID_DIGIMON_V1_JB)
                "digimonv1es.bin", "digimon_v1_es.bin", "digimonv1en.bin" -> listOf(ID_DIGIMON_V1_ES)
                "digimonv2j.bin", "digimon_v2_j.bin", "digimonv2.bin" -> listOf(ID_DIGIMON_V2_J)
                "digimonv3j.bin", "digimon_v3_j.bin", "digimonv3.bin" -> listOf(ID_DIGIMON_V3_J)
                "digimonv4j.bin", "digimon_v4_j.bin", "digimonv4.bin" -> listOf(ID_DIGIMON_V4_J)

                // Digimon Color (JP & EN exact filenames from ROM pack)
                "dmc_v1_base.bin" -> listOf(ID_DIGIMON_COLOR)
                "dmc_v1_en.bin" -> listOf("${ID_DIGIMON_COLOR}__v1_en")
                "dmc_v2_base.bin" -> listOf("${ID_DIGIMON_COLOR}__v2_jp")
                "dmc_v2_en.bin" -> listOf("${ID_DIGIMON_COLOR}__v2_en")
                "dmc_v3_base.bin" -> listOf("${ID_DIGIMON_COLOR}__v3_jp")
                "dmc_v3_en.bin" -> listOf("${ID_DIGIMON_COLOR}__v3_en")
                "dmc_v4_base.bin" -> listOf("${ID_DIGIMON_COLOR}__v4_jp")
                "dmc_v4_en.bin" -> listOf("${ID_DIGIMON_COLOR}__v4_en")
                "dmc_v5_base.bin" -> listOf("${ID_DIGIMON_COLOR}__v5_jp")
                "dmc_v5_en.bin" -> listOf("${ID_DIGIMON_COLOR}__v5_en")
                "dmc_mh.bin" -> listOf("${ID_DIGIMON_COLOR}__mh_jp")
                "dmc_monsterhunter_en.bin" -> listOf("${ID_DIGIMON_COLOR}__mh_en")
                "dmc_godzilla.bin" -> listOf("${ID_DIGIMON_COLOR}__godzilla_jp")
                "dmc_godzilla_en.bin" -> listOf("${ID_DIGIMON_COLOR}__godzilla_en")

                // Digimon Pendulum Color (V0-V9 & Godzilla exact filenames from ROM pack)
                "penc_0_virusbusters.bin" -> listOf("${ID_DIGIMON_PENC}__v0")
                "penc_1_naturespirits.bin" -> listOf(ID_DIGIMON_PENC)
                "penc_2_deepsavers.bin" -> listOf("${ID_DIGIMON_PENC}__v2")
                "penc_3_nightmaresoldiers.bin" -> listOf("${ID_DIGIMON_PENC}__v3")
                "penc_4_windguardians.bin" -> listOf("${ID_DIGIMON_PENC}__v4")
                "penc_5_metalempire.bin" -> listOf("${ID_DIGIMON_PENC}__v5")
                "penc_6_saiyuwarriors.bin" -> listOf("${ID_DIGIMON_PENC}__v6")
                "penc_7_tohobraves.bin" -> listOf("${ID_DIGIMON_PENC}__v7")
                "penc_8_celestialwalker.bin" -> listOf("${ID_DIGIMON_PENC}__v8")
                "penc_9_astralsentinel.bin" -> listOf("${ID_DIGIMON_PENC}__v9")
                "penc_godzilla.bin" -> listOf("${ID_DIGIMON_PENC}__godzilla")
                else -> emptyList()
            }
            if (direct.isNotEmpty()) return direct

            // Smart normalized matcher for minor filename variations across nested folders
            val norm = base.removeSuffix(".bin").removeSuffix(".rom").removeSuffix(".tnx").replace(Regex("[^a-z0-9]"), "")
            val isEn = norm.endsWith("en") || norm.contains("english") || norm.contains("enpatch") || norm.contains("patched")
            return when {
                norm.contains("hexagontchi") || norm.contains("hexagon") ->
                    listOf(if (isEn) "${ID_HEXAGONTCHI}__en" else ID_HEXAGONTCHI)
                norm.contains("mylab") -> listOf(ID_PARADISE_MYLAB)
                norm.contains("some") && norm.contains("fairy") -> listOf("${ID_ON_MEETS}__some_fairy")
                norm.contains("some") && norm.contains("magic") -> listOf("${ID_ON_MEETS}__some_magic")
                norm.contains("yasashii") && isEn -> listOf("${ID_YASASHII}__en")
                norm.contains("yasashii") -> listOf(ID_YASASHII)
                norm.contains("devilgotch") && norm.contains("color") -> listOf(ID_MONSTER)
                norm.contains("tamagotchimonster") -> listOf(ID_MONSTER)
                norm.contains("devilgotch") || norm.startsWith("devil") -> listOf(ID_DEVILGOTCHI)
                norm.contains("pendulum") || norm.startsWith("penc") -> when {
                    norm.contains("godzilla") -> listOf("${ID_DIGIMON_PENC}__godzilla")
                    norm.contains("v0") || norm.contains("ver0") || norm.contains("virus") -> listOf("${ID_DIGIMON_PENC}__v0")
                    norm.contains("v9") || norm.contains("ver9") || norm.contains("astral") -> listOf("${ID_DIGIMON_PENC}__v9")
                    norm.contains("v8") || norm.contains("ver8") || norm.contains("celestial") -> listOf("${ID_DIGIMON_PENC}__v8")
                    norm.contains("v7") || norm.contains("ver7") || norm.contains("toho") -> listOf("${ID_DIGIMON_PENC}__v7")
                    norm.contains("v6") || norm.contains("ver6") || norm.contains("saiyu") -> listOf("${ID_DIGIMON_PENC}__v6")
                    norm.contains("v5") || norm.contains("ver5") || norm.contains("metal") -> listOf("${ID_DIGIMON_PENC}__v5")
                    norm.contains("v4") || norm.contains("ver4") || norm.contains("wind") -> listOf("${ID_DIGIMON_PENC}__v4")
                    norm.contains("v3") || norm.contains("ver3") || norm.contains("nightmare") -> listOf("${ID_DIGIMON_PENC}__v3")
                    norm.contains("v2") || norm.contains("ver2") || norm.contains("deep") -> listOf("${ID_DIGIMON_PENC}__v2")
                    norm.contains("v1") || norm.contains("ver1") || norm.contains("nature") -> listOf(ID_DIGIMON_PENC)
                    else -> emptyList()
                }
                norm.contains("digimoncolor") || norm.startsWith("dmc") -> when {
                    norm.contains("monsterhunter") || norm.contains("mh") -> listOf(if (isEn) "${ID_DIGIMON_COLOR}__mh_en" else "${ID_DIGIMON_COLOR}__mh_jp")
                    norm.contains("godzilla") -> listOf(if (isEn) "${ID_DIGIMON_COLOR}__godzilla_en" else "${ID_DIGIMON_COLOR}__godzilla_jp")
                    norm.contains("v5") || norm.contains("ver5") -> listOf(if (isEn) "${ID_DIGIMON_COLOR}__v5_en" else "${ID_DIGIMON_COLOR}__v5_jp")
                    norm.contains("v4") || norm.contains("ver4") -> listOf(if (isEn) "${ID_DIGIMON_COLOR}__v4_en" else "${ID_DIGIMON_COLOR}__v4_jp")
                    norm.contains("v3") || norm.contains("ver3") -> listOf(if (isEn) "${ID_DIGIMON_COLOR}__v3_en" else "${ID_DIGIMON_COLOR}__v3_jp")
                    norm.contains("v2") || norm.contains("ver2") -> listOf(if (isEn) "${ID_DIGIMON_COLOR}__v2_en" else "${ID_DIGIMON_COLOR}__v2_jp")
                    norm.contains("v1") || norm.contains("ver1") -> listOf(if (isEn) "${ID_DIGIMON_COLOR}__v1_en" else ID_DIGIMON_COLOR)
                    else -> emptyList()
                }
                norm.startsWith("digimonv1") -> when {
                    norm.endsWith("jb") -> listOf(ID_DIGIMON_V1_JB)
                    norm.endsWith("es") || isEn -> listOf(ID_DIGIMON_V1_ES)
                    else -> listOf(ID_DIGIMON_V1_JA)
                }
                norm.startsWith("digimonv2") -> listOf(ID_DIGIMON_V2_J)
                norm.startsWith("digimonv3") -> listOf(ID_DIGIMON_V3_J)
                norm.startsWith("digimonv4") -> listOf(ID_DIGIMON_V4_J)
                else -> emptyList()
            }
        }
    }

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private val bundledAssetsDir = "bricks"
    private val importedDir: File get() = File(context.filesDir, "imported_games").apply { mkdirs() }
    private val userRomsDir: File get() = File(context.filesDir, "user_roms").apply { mkdirs() }
    private val customShellsDir: File get() = File(context.filesDir, "custom_shells").apply { mkdirs() }
    private val vdpDir: File get() = File(context.filesDir, "vdp_roms").apply { mkdirs() }
    private val tamaGoFiguresDir: File get() = File(context.filesDir, "tamago_figures").apply { mkdirs() }
    private val extractedRomsDir: File get() = File(context.cacheDir, "extracted_roms").apply { mkdirs() }
    private val savesDir: File get() = File(context.filesDir, "saves").apply { mkdirs() }
    private val tamaSavesDir: File get() = File(context.filesDir, "tamaemu_saves").apply { mkdirs() }
    private val statesDir: File get() = File(context.filesDir, "states").apply { mkdirs() }
    private val vramDir: File get() = File(context.filesDir, "vram_snapshots").apply { mkdirs() }

    private var cachedBundledFileMap: Map<String, String>? = null

    private fun getBundledAssetMap(): Map<String, String> {
        cachedBundledFileMap?.let { return it }
        val files = context.assets.list(bundledAssetsDir) ?: emptyArray()
        val map = LinkedHashMap<String, String>(files.size)
        for (f in files) {
            map[f.lowercase()] = f
        }
        cachedBundledFileMap = map
        return map
    }

    private fun findBundledAsset(rawPath: String?): String? {
        if (rawPath.isNullOrBlank()) return null
        val fileName = rawPath.substringAfterLast('/').substringAfterLast('\\')
        return getBundledAssetMap()[fileName.lowercase()]
    }

    private fun listSafFiles(treeUriString: String?): Map<String, DocumentFile> {
        if (treeUriString.isNullOrBlank()) return emptyMap()
        return runCatching {
            val treeUri = Uri.parse(treeUriString)
            val root = DocumentFile.fromTreeUri(context, treeUri) ?: return emptyMap()
            val map = LinkedHashMap<String, DocumentFile>()
            fun scan(dir: DocumentFile, depth: Int) {
                if (depth > 2) return
                for (child in dir.listFiles()) {
                    val name = child.name ?: continue
                    if (child.isDirectory) {
                        scan(child, depth + 1)
                    } else {
                        map[name.lowercase()] = child
                    }
                }
            }
            scan(root, 0)
            map
        }.getOrDefault(emptyMap())
    }

    suspend fun loadCatalog(prefs: AppPreferencesState): List<BrickGameEntry> = withContext(Dispatchers.IO) {
        val results = mutableListOf<BrickGameEntry>()
        val seenIds = mutableSetOf<String>()
        val bundledMap = getBundledAssetMap()
        val safMap = listSafFiles(prefs.systemFolderUri)

        // 1. User-imported .brick files stored locally
        importedDir.listFiles { f -> f.extension.equals("brick", ignoreCase = true) }
            ?.sortedBy { it.name.lowercase() }
            ?.forEach { file ->
                runCatching {
                    val text = file.readText()
                    parseBrickEntry(
                        jsonText = text,
                        fileName = file.name,
                        isImported = true,
                        sourceUri = file.absolutePath,
                        bundledMap = bundledMap,
                        safMap = safMap,
                        prefs = prefs
                    )
                }.getOrNull()?.let { entry ->
                    if (seenIds.add(entry.id)) results.add(entry)
                }
            }

        // 2. .brick files discovered inside user's linked SAF System Folder
        safMap.values
            .filter { (it.name ?: "").endsWith(".brick", ignoreCase = true) }
            .sortedBy { (it.name ?: "").lowercase() }
            .forEach { doc ->
                runCatching {
                    val text = context.contentResolver.openInputStream(doc.uri)?.bufferedReader()?.use { it.readText() }
                        ?: return@runCatching null
                    parseBrickEntry(
                        jsonText = text,
                        fileName = doc.name ?: "custom.brick",
                        isImported = true,
                        sourceUri = doc.uri.toString(),
                        bundledMap = bundledMap,
                        safMap = safMap,
                        prefs = prefs
                    )
                }.getOrNull()?.let { entry ->
                    if (seenIds.add(entry.id)) results.add(entry)
                }
            }

        // 3. All bundled BrickEmuPy .brick configs
        bundledMap.values
            .filter { it.endsWith(".brick", ignoreCase = true) }
            .sortedBy { it.lowercase() }
            .forEach { assetName ->
                runCatching {
                    val text = context.assets.open("$bundledAssetsDir/$assetName")
                        .bufferedReader().use { it.readText() }
                    parseBrickEntry(
                        jsonText = text,
                        fileName = assetName,
                        isImported = false,
                        sourceUri = null,
                        bundledMap = bundledMap,
                        safMap = safMap,
                        prefs = prefs
                    )
                }.getOrNull()?.let { entry ->
                    if (seenIds.add(entry.id)) results.add(entry)
                }
            }

        // 4. Built-in Tamagotchi edition & language sub-variants (Plus Color, iD, iD L, ON/Meets, Paradise, etc.)
        val byId = results.associateBy { it.id }
        for (spec in BUILTIN_VARIANTS) {
            val base = byId[spec.baseEntryId] ?: continue
            if (!seenIds.add(spec.variantId)) continue
            val overridePath = prefs.romOverrides[spec.variantId]
            val hasOverride = !overridePath.isNullOrBlank() && File(overridePath).exists()
            val hasAliasSaf = spec.romAliases.any { safMap.containsKey(it) }
            val hasAliasImported = spec.romAliases.any { File(importedDir, it).exists() }
            val hasExternal = hasOverride || hasAliasSaf || hasAliasImported
            val shellSpec = SHELL_DEFAULTS[spec.baseEntryId]
            results.add(
                base.copy(
                    id = spec.variantId,
                    displayName = "${spec.modelGroupTitle} • ${spec.variantLabel}",
                    hasExternalRom = hasExternal,
                    releaseOrder = spec.releaseOrder,
                    releaseYear = spec.releaseYear,
                    baseEntryId = spec.baseEntryId,
                    modelGroupId = spec.modelGroupId,
                    modelGroupTitle = spec.modelGroupTitle,
                    variantLabel = spec.variantLabel,
                    isCustomSession = false,
                    parentRomFallbackId = null,
                    defaultShellName = spec.defaultShellName ?: shellSpec?.label ?: base.defaultShellName,
                    defaultShellAssetOverride = spec.defaultShellAssetOverride ?: shellSpec?.overrideAssetPath ?: base.defaultShellAssetOverride,
                    colorDeviceKeyOverride = spec.colorDeviceKeyOverride ?: base.colorDeviceKeyOverride
                )
            )
        }

        // 5. User-created co-current Tamagotchi multi-sessions ("+ Start New Tama")
        val allById = results.associateBy { it.id }
        for (sess in prefs.customSessions) {
            val base = allById[sess.baseEntryId] ?: continue
            if (!seenIds.add(sess.sessionId)) continue
            val ownOverride = prefs.romOverrides[sess.sessionId]
            val baseOverride = prefs.romOverrides[sess.baseEntryId]
            val hasOwnRom = !ownOverride.isNullOrBlank() && File(ownOverride).exists()
            val hasBaseRom = (!baseOverride.isNullOrBlank() && File(baseOverride).exists()) || base.hasExternalRom
            results.add(
                base.copy(
                    id = sess.sessionId,
                    displayName = "${base.modelGroupTitle} • ${sess.label}",
                    hasExternalRom = hasOwnRom || hasBaseRom,
                    baseEntryId = base.baseEntryId,
                    modelGroupId = sess.modelGroupId.ifBlank { base.modelGroupId },
                    modelGroupTitle = base.modelGroupTitle,
                    variantLabel = sess.label,
                    isCustomSession = true,
                    parentRomFallbackId = sess.baseEntryId,
                    defaultShellAssetOverride = sess.defaultShellAsset ?: base.defaultShellAssetOverride,
                    colorDeviceKeyOverride = sess.colorDeviceKey ?: base.colorDeviceKeyOverride
                )
            )
        }

        results.sortedWith(
            compareBy<BrickGameEntry> { GameNameFormatter.categoryPriority(it.category) }
                .thenBy { it.releaseOrder }
                .thenBy { it.isCustomSession }
                .thenByDescending {
                    if (it.category == com.brickemupy.android.model.GameCategory.TAMAGOTCHI ||
                        it.category == com.brickemupy.android.model.GameCategory.DIGIMON
                    ) true else it.isPlayable
                }
                .thenBy { it.displayName.lowercase() }
        )
    }

    private fun parseBrickEntry(
        jsonText: String,
        fileName: String,
        isImported: Boolean,
        sourceUri: String?,
        bundledMap: Map<String, String>,
        safMap: Map<String, DocumentFile>,
        prefs: AppPreferencesState
    ): BrickGameEntry {
        val root = json.parseToJsonElement(jsonText).jsonObject
        val id = root["id"]?.jsonPrimitive?.content ?: fileName.removeSuffix(".brick")
        val core = root["core"]?.jsonPrimitive?.content ?: "UNKNOWN"
        val clockHz = root["clock"]?.jsonPrimitive?.longOrNull ?: 512000L
        val facePath = root["face_path"]?.jsonPrimitive?.content ?: ""
        val credits = root["credits"]?.jsonPrimitive?.content ?: ""

        val maskOpts = root["mask_options"]?.jsonObject
        val romPathRaw = maskOpts?.get("rom_path")?.jsonPrimitive?.content
        val soundRomPathRaw = maskOpts?.get("sound_rom_path")?.jsonPrimitive?.content
        val colorDeviceKey = maskOpts?.get("tamaemu_device")?.jsonPrimitive?.content

        val romKey = romPathRaw?.substringAfterLast('/')?.substringAfterLast('\\')?.lowercase()
        val aliasKeys = colorDeviceKey?.let { COLOR_ROM_ALIASES[it] } ?: emptyList()
        val hasBundledRom = romKey != null && bundledMap.containsKey(romKey)

        val overridePath = prefs.romOverrides[id]
        val hasOverrideFile = !overridePath.isNullOrBlank() && File(overridePath).exists()
        val hasSafRom = (romKey != null && safMap.containsKey(romKey)) || aliasKeys.any { safMap.containsKey(it) }
        val hasImportedLocalRom = (romKey != null && File(importedDir, romKey).exists()) ||
            aliasKeys.any { File(importedDir, it).exists() }
        val hasExternalRom = hasOverrideFile || hasSafRom || hasImportedLocalRom

        val buttons = mutableListOf<BrickButtonDef>()
        root["buttons"]?.jsonObject?.forEach { (btnName, btnVal) ->
            val hotKeys = btnVal.jsonObject["hot_keys"]?.jsonArray
                ?.mapNotNull { it.jsonPrimitive.intOrNull } ?: emptyList()
            buttons.add(BrickButtonDef(btnName, hotKeys))
        }

        val displayObj = root["display"]?.jsonObject
        val displayDefaults = BrickDisplayDefaults(
            motionBlur = displayObj?.get("motion_blur")?.jsonPrimitive?.floatOrNull ?: 0.6f,
            ghostSegments = displayObj?.get("ghost_segments")?.jsonPrimitive?.floatOrNull ?: 0.02f,
            shadow = displayObj?.get("shadow")?.jsonPrimitive?.floatOrNull ?: 5f
        )

        val svgOutputs = root["peripherals"]?.jsonObject
            ?.get("svg_output")?.jsonObject?.keys?.toList() ?: emptyList()

        val (defaultReleaseOrder, defaultReleaseYear) = GameNameFormatter.releaseInfo(fileName)
        val groupMeta = MODEL_GROUPS[id]
        val shellDefault = SHELL_DEFAULTS[id]
        val formattedTitle = GameNameFormatter.formatTitle(fileName)
        val displayTitle = if (groupMeta != null) {
            "${groupMeta.groupTitle} • ${groupMeta.primaryVariantLabel}"
        } else {
            formattedTitle
        }

        return BrickGameEntry(
            id = id,
            fileName = fileName,
            displayName = displayTitle,
            core = core,
            clockHz = clockHz,
            category = GameNameFormatter.categorize(fileName, isImported),
            credits = credits,
            facePathRaw = facePath,
            romPathRaw = romPathRaw,
            soundRomPathRaw = soundRomPathRaw,
            hasBundledRom = hasBundledRom,
            hasExternalRom = hasExternalRom,
            isImported = isImported,
            sourceUri = sourceUri,
            buttons = buttons,
            displayDefaults = displayDefaults,
            svgOutputElements = svgOutputs,
            rawConfigJson = root,
            releaseOrder = groupMeta?.releaseOrder ?: defaultReleaseOrder,
            releaseYear = groupMeta?.releaseYear ?: defaultReleaseYear,
            baseEntryId = id,
            modelGroupId = groupMeta?.groupId ?: id,
            modelGroupTitle = groupMeta?.groupTitle ?: formattedTitle,
            variantLabel = groupMeta?.primaryVariantLabel,
            isCustomSession = false,
            parentRomFallbackId = null,
            defaultShellName = shellDefault?.label ?: "Default Shell",
            defaultShellAssetOverride = shellDefault?.overrideAssetPath,
            colorDeviceKeyOverride = colorDeviceKey
        )
    }

    /**
     * Copies a user-selected file (via SAF OpenDocument) into app storage.
     */
    suspend fun importUserRomForGame(gameId: String, uri: Uri, isSoundRom: Boolean): String = withContext(Dispatchers.IO) {
        val ext = if (isSoundRom) "srom" else "bin"
        val safe = safeId(gameId)
        val dest = File(userRomsDir, "${safe}_${if (isSoundRom) "sound" else "main"}.$ext")
        context.contentResolver.openInputStream(uri)?.use { input ->
            dest.outputStream().use { out -> input.copyTo(out) }
        } ?: throw IllegalStateException("Cannot read selected file from system storage")
        dest.absolutePath
    }

    suspend fun importVdpFileForGame(gameId: String, uri: Uri): String = withContext(Dispatchers.IO) {
        val rawName = queryDisplayName(uri) ?: "pierce.vdp"
        val cleanName = rawName.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val dest = File(vdpDir, "${safeId(gameId)}_$cleanName")
        context.contentResolver.openInputStream(uri)?.use { input ->
            dest.outputStream().use { out -> input.copyTo(out) }
        } ?: throw IllegalStateException("Cannot read selected VDP file from system storage")
        dest.absolutePath
    }

    suspend fun importTamaGoFigure(uri: Uri): File = withContext(Dispatchers.IO) {
        val rawName = queryDisplayName(uri) ?: "gotchi_figure_${System.currentTimeMillis() % 10000}.bin"
        val cleanName = rawName.replace(Regex("[^A-Za-z0-9._ -]"), "_").trim().ifBlank { "gotchi_figure.bin" }
        val dest = File(tamaGoFiguresDir, cleanName)
        context.contentResolver.openInputStream(uri)?.use { input ->
            dest.outputStream().use { out -> input.copyTo(out) }
        } ?: throw IllegalStateException("Cannot read selected Gotchi Figure file from system storage")
        dest
    }

    fun hasTamaGoFigureHeader(file: File): Boolean {
        if (!file.isFile || file.length() !in 64L..2_097_152L) return false
        return runCatching {
            java.io.FileInputStream(file).use { fis ->
                val hdr = ByteArray(4)
                fis.read(hdr) >= 3 &&
                    (hdr[1].toInt() and 0xFF) == 0xAA &&
                    (hdr[2].toInt() and 0xFF) == 0x55
            }
        }.getOrDefault(false)
    }

    fun isTamaGoFigureCandidate(
        nameLower: String,
        relPathLower: String,
        sizeBytes: Long,
        file: File? = null
    ): Boolean {
        if (sizeBytes !in 64L..2_097_152L) return false
        val validExt = nameLower.endsWith(".bin") || nameLower.endsWith(".fig") || nameLower.endsWith(".rom")
        if (!validExt) return false
        // Exact TamaCube tamago.cpp:389 binary signature check (`xx AA 55`) catches ANY Gotchi Figure regardless of filename!
        if (file != null && hasTamaGoFigureHeader(file)) return true
        if (sizeBytes < 16_384L) return false
        val inFigureDir = relPathLower.contains("figure") || relPathLower.contains("gotchi_fig") || relPathLower.contains("tamago_fig")
        if (inFigureDir) return true
        return nameLower.endsWith(".fig") ||
            nameLower.contains("figure") ||
            nameLower.contains("gotchi_fig") ||
            (relPathLower.contains("tamago") && (
                nameLower.contains("lite") || nameLower.contains("mametchi") || nameLower.contains("memetchi") ||
                    nameLower.contains("kuchipatchi") || nameLower.contains("chamametchi") ||
                    nameLower.contains("kuromametchi") || nameLower.contains("kikitchi") ||
                    nameLower.contains("ringotchi") || nameLower.contains("violetchi") ||
                    nameLower.contains("makiko") || nameLower.contains("sebire") ||
                    nameLower.contains("shimashimatchi") || nameLower.contains("lovelitchi") ||
                    nameLower.contains("grippatchi") || nameLower.contains("ponytchi")
                ))
    }

    fun listTamaGoFigures(): List<File> {
        val seen = LinkedHashMap<String, File>()
        tamaGoFiguresDir.listFiles()?.sortedBy { it.name.lowercase() }?.forEach { f ->
            if (f.isFile && f.length() > 0L) seen[f.name.lowercase()] = f
        }
        val packDir = File(userRomsDir, "archive_pack")
        if (packDir.isDirectory) {
            fun walk(dir: File) {
                dir.listFiles()?.sortedBy { it.name.lowercase() }?.forEach { child ->
                    if (child.isDirectory && !child.name.startsWith(".") && child.name != "__MACOSX") {
                        walk(child)
                    } else if (child.isFile) {
                        val rel = child.absolutePath.removePrefix(packDir.absolutePath).replace('\\', '/').lowercase()
                        if (isTamaGoFigureCandidate(child.name.lowercase(), rel, child.length(), child)) {
                            seen.putIfAbsent(child.name.lowercase(), child)
                        }
                    }
                }
            }
            walk(packDir)
        }
        return seen.values.toList()
    }

    suspend fun importCustomShellSvg(gameId: String, uri: Uri): DeviceShellOption = withContext(Dispatchers.IO) {
        val rawName = queryDisplayName(uri) ?: "custom_shell_${System.currentTimeMillis()}.svg"
        val base = rawName.removeSuffix(".svg").removeSuffix(".SVG").replace(Regex("[^A-Za-z0-9 _-]"), "").ifBlank { "Custom Shell" }
        val gameShellDir = File(customShellsDir, safeId(gameId)).apply { mkdirs() }
        val safeFileName = "${base.replace(' ', '_')}_${System.currentTimeMillis() % 10000}.svg"
        val dest = File(gameShellDir, safeFileName)
        context.contentResolver.openInputStream(uri)?.use { input ->
            dest.outputStream().use { out -> input.copyTo(out) }
        } ?: throw IllegalStateException("Cannot read selected SVG shell")
        DeviceShellOption(
            id = safeFileName,
            name = base,
            spec = "file:${dest.absolutePath}",
            isCustomImported = true
        )
    }

    suspend fun listShellOptionsForGame(entry: BrickGameEntry): List<DeviceShellOption> =
        listShellOptionsForGame(
            gameId = entry.id,
            manifestLookupId = entry.baseEntryId,
            defaultName = entry.defaultShellName,
            defaultAssetOverride = entry.defaultShellAssetOverride
        )

    suspend fun listShellOptionsForGame(
        gameId: String,
        manifestLookupId: String = gameId,
        defaultName: String? = null,
        defaultAssetOverride: String? = null
    ): List<DeviceShellOption> = withContext(Dispatchers.IO) {
        val baseId = manifestLookupId.substringBefore("__")
        val shellSpec = SHELL_DEFAULTS[gameId] ?: SHELL_DEFAULTS[baseId]
        val resolvedDefaultName = defaultName?.takeIf { it.isNotBlank() && it != "Default Shell" }
            ?: shellSpec?.label
            ?: "Default Shell"
        val resolvedDefaultAsset = defaultAssetOverride ?: shellSpec?.overrideAssetPath

        val out = mutableListOf(
            DeviceShellOption(id = "default", name = resolvedDefaultName, spec = "")
        )
        runCatching {
            val manifestText = context.assets.open("$bundledAssetsDir/shells/shells_manifest.json")
                .bufferedReader().use { it.readText() }
            val root = json.parseToJsonElement(manifestText).jsonObject
            val arr = root[gameId]?.jsonArray ?: root[manifestLookupId]?.jsonArray ?: root[baseId]?.jsonArray
            arr?.forEach { elem ->
                val obj = elem.jsonObject
                val sid = obj["id"]?.jsonPrimitive?.content ?: return@forEach
                val sname = obj["name"]?.jsonPrimitive?.content ?: sid
                val ap = obj["assetPath"]?.jsonPrimitive?.content ?: return@forEach
                // Skip duplicates when a new SVG shell has replaced the old default or shares the default's exact name
                if (resolvedDefaultAsset != null && ap.equals(resolvedDefaultAsset, ignoreCase = true)) {
                    return@forEach
                }
                if (resolvedDefaultName != "Default Shell" && sname.equals(resolvedDefaultName, ignoreCase = true)) {
                    return@forEach
                }
                out.add(DeviceShellOption(id = sid, name = sname, spec = "asset:$ap"))
            }
        }
        val gameShellDir = File(customShellsDir, safeId(gameId))
        gameShellDir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".svg", ignoreCase = true) }
            ?.sortedBy { it.name.lowercase() }
            ?.forEach { f ->
                val label = f.nameWithoutExtension.replace('_', ' ')
                out.add(
                    DeviceShellOption(
                        id = f.name,
                        name = label,
                        spec = "file:${f.absolutePath}",
                        isCustomImported = true
                    )
                )
            }
        out
    }

    private fun readFaceplateSvg(
        entry: BrickGameEntry,
        prefs: AppPreferencesState,
        safMap: Map<String, DocumentFile>
    ): String? {
        val overrideSpec = prefs.deviceShellOverrides[entry.id]
        if (!overrideSpec.isNullOrBlank()) {
            when {
                overrideSpec.startsWith("asset:") -> {
                    val rel = overrideSpec.removePrefix("asset:")
                    runCatching {
                        context.assets.open("$bundledAssetsDir/$rel").bufferedReader().use { it.readText() }
                    }.getOrNull()?.let { return it }
                }
                overrideSpec.startsWith("file:") -> {
                    val f = File(overrideSpec.removePrefix("file:"))
                    if (f.exists()) {
                        runCatching { f.readText() }.getOrNull()?.let { return it }
                    }
                }
            }
        }
        val defaultAsset = entry.defaultShellAssetOverride
            ?: SHELL_DEFAULTS[entry.baseEntryId]?.overrideAssetPath
        if (!defaultAsset.isNullOrBlank()) {
            runCatching {
                context.assets.open("$bundledAssetsDir/$defaultAsset").bufferedReader().use { it.readText() }
            }.getOrNull()?.let { return it }
        }
        return readTextResource(entry.facePathRaw, safMap)
    }

    /**
     * Re-parses ONLY the SVG shell scene (e.g. after switching device shell in Play tab)
     * without stopping or resetting the running emulator!
     */
    suspend fun reloadShellScene(
        entry: BrickGameEntry,
        prefs: AppPreferencesState
    ): BrickSvgScene? = withContext(Dispatchers.Default) {
        val safMap = withContext(Dispatchers.IO) { listSafFiles(prefs.systemFolderUri) }
        val svgText = withContext(Dispatchers.IO) { readFaceplateSvg(entry, prefs, safMap) } ?: return@withContext null
        BrickSvgScene.parse(
            rawSvgXml = svgText,
            buttonIds = entry.buttons.map { it.name }.toSet(),
            svgOutputIds = entry.svgOutputElements.toSet()
        )
    }

    /**
     * Imports a user-selected .brick, .svg, .bin, or .srom file from SAF into imported_games/.
     * Returns the parsed BrickGameEntry if it was a .brick file, or null if it was a supporting asset/ROM.
     */
    suspend fun importDocumentFile(uri: Uri, prefs: AppPreferencesState): BrickGameEntry? = withContext(Dispatchers.IO) {
        val name = queryDisplayName(uri) ?: "imported_${System.currentTimeMillis()}.brick"
        val dest = File(importedDir, name)
        context.contentResolver.openInputStream(uri)?.use { input ->
            dest.outputStream().use { out -> input.copyTo(out) }
        } ?: throw IllegalStateException("Unable to open selected document")

        if (name.endsWith(".brick", ignoreCase = true)) {
            val bundledMap = getBundledAssetMap()
            val safMap = listSafFiles(prefs.systemFolderUri)
            parseBrickEntry(
                jsonText = dest.readText(),
                fileName = name,
                isImported = true,
                sourceUri = dest.absolutePath,
                bundledMap = bundledMap,
                safMap = safMap,
                prefs = prefs
            )
        } else {
            null
        }
    }

    private fun queryDisplayName(uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/')
    }

    private fun resolveRomPathForEntry(
        entry: BrickGameEntry,
        prefs: AppPreferencesState,
        safMap: Map<String, DocumentFile>,
        colorDeviceKey: String?
    ): String? {
        val rawRom = entry.romPathRaw ?: return null
        val directOverride = prefs.romOverrides[entry.id]
            ?: entry.parentRomFallbackId?.let { prefs.romOverrides[it] }
        if (!directOverride.isNullOrBlank()) {
            val f = File(directOverride)
            if (f.exists() && f.length() > 0L) return f.absolutePath
        }
        val variantAliases = VARIANT_ROM_ALIASES[entry.id]
        if (variantAliases != null) {
            // Built-in edition/language sub-variant: only match its own explicit override or edition-specific filename aliases
            val importedFiles = importedDir.listFiles()
            for (cand in variantAliases) {
                importedFiles?.firstOrNull { it.name.equals(cand, ignoreCase = true) }?.let { return it.absolutePath }
                safMap[cand]?.let { doc ->
                    val target = File(extractedRomsDir, "saf_${doc.name ?: cand}")
                    if (!target.exists() || target.length() != doc.length()) {
                        context.contentResolver.openInputStream(doc.uri)?.use { input -> copyStreamToFile(input, target) }
                    }
                    if (target.exists() && target.length() > 0L) return target.absolutePath
                }
            }
            return null
        }
        val aliasKeys = colorDeviceKey?.let { COLOR_ROM_ALIASES[it] } ?: emptyList()
        return resolveBinaryToFilePath(
            rawPath = rawRom,
            overridePath = directOverride,
            safMap = safMap,
            aliasNames = aliasKeys
        )
    }

    /**
     * Resolves all ROMs, EEPROM save paths, and parses the SVG faceplate into a ready-to-run session.
     */
    suspend fun prepareSession(
        entry: BrickGameEntry,
        prefs: AppPreferencesState
    ): PreparedGameSession = withContext(Dispatchers.Default) {
        val rawObj = entry.rawConfigJson
            ?: throw IllegalStateException("Game configuration is missing")
        val safMap = withContext(Dispatchers.IO) { listSafFiles(prefs.systemFolderUri) }

        // 1. Resolve SVG faceplate text (honoring per-device shell selection and updated default shells!)
        val svgText = withContext(Dispatchers.IO) {
            readFaceplateSvg(entry, prefs, safMap)
        } ?: throw IllegalStateException("Faceplate SVG not found: ${entry.facePathRaw}")

        val colorDeviceKey = entry.colorDeviceKeyOverride
            ?: rawObj["mask_options"]?.jsonObject?.get("tamaemu_device")?.jsonPrimitive?.content

        // 2. Resolve main ROM & optional sound ROM into real filesystem paths
        val resolvedRomPath = entry.romPathRaw?.let { rawRom ->
            withContext(Dispatchers.IO) {
                resolveRomPathForEntry(entry, prefs, safMap, colorDeviceKey)
            } ?: throw MissingRomException(
                gameEntry = entry,
                missingFileName = rawRom.substringAfterLast('/').substringAfterLast('\\')
            )
        }

        val resolvedSoundRomPath = entry.soundRomPathRaw?.let { rawSrom ->
            withContext(Dispatchers.IO) {
                resolveBinaryToFilePath(
                    rawPath = rawSrom,
                    overridePath = prefs.soundRomOverrides[entry.id]
                        ?: entry.parentRomFallbackId?.let { prefs.soundRomOverrides[it] },
                    safMap = safMap
                )
            }
        }

        // 3. Rewrite mask_options & peripherals (EEPROM path) cleanly in config JSON
        val rewrittenObj = buildJsonObject {
            for ((k, v) in rawObj) {
                when (k) {
                    "mask_options" -> {
                        val mo = v.jsonObject
                        put("mask_options", buildJsonObject {
                            for ((mk, mv) in mo) {
                                when {
                                    mk == "rom_path" && resolvedRomPath != null ->
                                        put(mk, JsonPrimitive(resolvedRomPath))
                                    mk == "sound_rom_path" && resolvedSoundRomPath != null ->
                                        put(mk, JsonPrimitive(resolvedSoundRomPath))
                                    else -> put(mk, mv)
                                }
                            }
                        })
                    }
                    "peripherals" -> {
                        val periphs = v.jsonObject
                        put("peripherals", buildJsonObject {
                            for ((pk, pv) in periphs) {
                                if (pk == "HT24LCXX") {
                                    val eepromObj = pv.jsonObject
                                    val safeId = entry.id.replace(Regex("[^A-Za-z0-9_-]"), "_")
                                    val eepromFile = File(savesDir, "${safeId}_eeprom.bin")
                                    put(pk, buildJsonObject {
                                        for ((ek, ev) in eepromObj) {
                                            if (ek == "path") {
                                                put(ek, JsonPrimitive(eepromFile.absolutePath))
                                            } else {
                                                put(ek, ev)
                                            }
                                        }
                                    })
                                } else {
                                    put(pk, pv)
                                }
                            }
                        })
                    }
                    "disasm_roots" -> {
                        // Skip large disassembly tables on Android runtime for instant startup
                    }
                    else -> put(k, v)
                }
            }
        }

        val scene = BrickSvgScene.parse(
            rawSvgXml = svgText,
            buttonIds = entry.buttons.map { it.name }.toSet(),
            svgOutputIds = entry.svgOutputElements.toSet()
        )

        val colorSavePath = if (entry.usesFramebufferEngine) {
            File(tamaSavesDir, "${safeId(entry.id)}.sav").absolutePath
        } else null

        val resolvedBiosPath = if (entry.isDmcColor) {
            val dmcBiosDir = File(userRomsDir, "dmc_bios")
            val explicit = prefs.biosOverrides[entry.id]
                ?: prefs.biosOverrides[entry.baseEntryId]
                ?: entry.parentRomFallbackId?.let { prefs.biosOverrides[it] }
            val fallbackFile = if (entry.isPendulumColor) {
                File(dmcBiosDir, "internal_rom_231024A.bin").takeIf { it.isFile && it.length() == 65536L }
                    ?: File(dmcBiosDir, "internal_rom_221017A.bin").takeIf { it.isFile && it.length() == 65536L }
            } else {
                File(dmcBiosDir, "internal_rom_221017A.bin").takeIf { it.isFile && it.length() == 65536L }
            }
            explicit?.takeIf { File(it).isFile } ?: fallbackFile?.absolutePath
        } else null

        PreparedGameSession(
            entry = entry,
            resolvedConfigJson = rewrittenObj.toString(),
            svgScene = scene,
            resolvedRomPath = resolvedRomPath,
            colorDeviceKey = colorDeviceKey,
            colorSavePath = colorSavePath,
            resolvedBiosPath = resolvedBiosPath
        )
    }

    private fun readTextResource(rawPath: String, safMap: Map<String, DocumentFile>): String? {
        val fileName = rawPath.substringAfterLast('/').substringAfterLast('\\')
        val lower = fileName.lowercase()

        // Priority 1: imported_games/
        importedDir.listFiles()?.firstOrNull { it.name.equals(fileName, ignoreCase = true) }?.let {
            return it.readText()
        }
        // Priority 2: user's linked SAF System Folder
        safMap[lower]?.let { doc ->
            context.contentResolver.openInputStream(doc.uri)?.bufferedReader()?.use { return it.readText() }
        }
        // Priority 3: bundled assets/bricks/ (including shells/ subdirectory)
        if (rawPath.contains("/shells/", ignoreCase = true) || rawPath.startsWith("shells/", ignoreCase = true)) {
            runCatching {
                context.assets.open("$bundledAssetsDir/shells/$fileName").bufferedReader().use { return it.readText() }
            }
        }
        findBundledAsset(rawPath)?.let { assetName ->
            context.assets.open("$bundledAssetsDir/$assetName").bufferedReader().use { return it.readText() }
        }
        return null
    }

    private fun resolveBinaryToFilePath(
        rawPath: String,
        overridePath: String?,
        safMap: Map<String, DocumentFile>,
        aliasNames: List<String> = emptyList()
    ): String? {
        // Priority 1: explicit per-game user-picked ROM override
        if (!overridePath.isNullOrBlank()) {
            val f = File(overridePath)
            if (f.exists() && f.length() > 0L) return f.absolutePath
        }

        val fileName = rawPath.substringAfterLast('/').substringAfterLast('\\')
        val candidateNames = (listOf(fileName.lowercase()) + aliasNames).distinct()

        // Priority 2: local imported_games/
        val importedFiles = importedDir.listFiles()
        for (cand in candidateNames) {
            importedFiles?.firstOrNull { it.name.equals(cand, ignoreCase = true) }?.let {
                return it.absolutePath
            }
        }

        // Priority 3: SAF System Folder (cached into extractedRomsDir)
        for (cand in candidateNames) {
            safMap[cand]?.let { doc ->
                val target = File(extractedRomsDir, "saf_${doc.name ?: cand}")
                if (!target.exists() || target.length() != doc.length()) {
                    context.contentResolver.openInputStream(doc.uri)?.use { input ->
                        copyStreamToFile(input, target)
                    }
                }
                if (target.exists() && target.length() > 0L) return target.absolutePath
            }
        }

        // Priority 4: bundled APK assets/bricks/ (case-insensitive)
        findBundledAsset(rawPath)?.let { assetName ->
            val target = File(extractedRomsDir, assetName)
            if (!target.exists() || target.length() == 0L) {
                context.assets.open("$bundledAssetsDir/$assetName").use { input ->
                    copyStreamToFile(input, target)
                }
            }
            return target.absolutePath
        }

        return null
    }

    private fun copyStreamToFile(input: InputStream, dest: File) {
        dest.parentFile?.mkdirs()
        dest.outputStream().use { out -> input.copyTo(out) }
    }

    private fun safeId(gameId: String): String = gameId.replace(Regex("[^A-Za-z0-9_-]"), "_")

    fun eepromFileFor(gameId: String): File = File(savesDir, "${safeId(gameId)}_eeprom.bin")

    fun colorSaveFileFor(gameId: String): File = File(tamaSavesDir, "${safeId(gameId)}.sav")

    fun saveStateBytes(gameId: String, bytes: ByteArray) {
        runCatching {
            val f = File(statesDir, "${safeId(gameId)}.state")
            f.writeBytes(bytes)
        }
    }

    fun loadStateBytes(gameId: String): ByteArray? {
        val f = File(statesDir, "${safeId(gameId)}.state")
        return if (f.exists() && f.length() > 0L) runCatching { f.readBytes() }.getOrNull() else null
    }

    fun deleteStateBytes(gameId: String) {
        runCatching {
            File(statesDir, "${safeId(gameId)}.state").delete()
            File(vramDir, "${safeId(gameId)}.vram").delete()
        }
    }

    fun deleteColorSaveFile(gameId: String) {
        runCatching {
            colorSaveFileFor(gameId).delete()
            eepromFileFor(gameId).delete()
        }
    }

    fun saveVramSnapshot(gameId: String, vram: ByteArray) {
        runCatching {
            val f = File(vramDir, "${safeId(gameId)}.vram")
            f.writeBytes(vram)
        }
    }

    fun loadVramSnapshot(gameId: String): ByteArray? {
        val f = File(vramDir, "${safeId(gameId)}.vram")
        return if (f.exists() && f.length() > 0L) runCatching { f.readBytes() }.getOrNull() else null
    }

    fun hasSavedStateFor(gameId: String): Boolean {
        val sid = safeId(gameId)
        return File(statesDir, "$sid.state").let { it.exists() && it.length() > 0L } ||
            colorSaveFileFor(gameId).let { it.exists() && it.length() > 0L } ||
            eepromFileFor(gameId).let { it.exists() && it.length() > 0L }
    }

    /** Exports a single device edition/session's isolated save state (.state, .sav, EEPROM, VRAM) into a ZIP stream. */
    fun exportDeviceStateBackup(
        gameId: String,
        displayName: String,
        outputStream: java.io.OutputStream
    ): Int {
        val sid = safeId(gameId)
        var count = 0
        ZipOutputStream(outputStream.buffered()).use { zos ->
            fun addIfPresent(file: File, entryName: String) {
                if (file.isFile && file.length() > 0L) {
                    zos.putNextEntry(ZipEntry(entryName))
                    file.inputStream().use { it.copyTo(zos) }
                    zos.closeEntry()
                    count++
                }
            }
            addIfPresent(File(statesDir, "$sid.state"), "state.bin")
            addIfPresent(colorSaveFileFor(gameId), "color.sav")
            addIfPresent(eepromFileFor(gameId), "eeprom.bin")
            addIfPresent(File(vramDir, "$sid.vram"), "vram.bin")

            val meta = buildJsonObject {
                put("app", JsonPrimitive("Emugotchi"))
                put("type", JsonPrimitive("single_device_state"))
                put("gameId", JsonPrimitive(gameId))
                put("displayName", JsonPrimitive(displayName))
                put("exportedAtMs", JsonPrimitive(System.currentTimeMillis()))
                put("filesCount", JsonPrimitive(count))
            }.toString()
            zos.putNextEntry(ZipEntry("device_save_meta.json"))
            zos.write(meta.toByteArray(Charsets.UTF_8))
            zos.closeEntry()
        }
        return count
    }

    /** Restores a single device edition/session's saved state from a backup ZIP stream. */
    fun importDeviceStateBackup(gameId: String, inputStream: InputStream): Int {
        val sid = safeId(gameId)
        var restored = 0
        ZipInputStream(inputStream.buffered()).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                if (!entry.isDirectory) {
                    val bytes = zis.readBytes()
                    if (bytes.isNotEmpty()) {
                        val base = entry.name.substringAfterLast('/')
                        when {
                            base == "state.bin" || base.endsWith(".state", ignoreCase = true) -> {
                                File(statesDir, "$sid.state").writeBytes(bytes)
                                restored++
                            }
                            base == "color.sav" || base.endsWith(".sav", ignoreCase = true) -> {
                                colorSaveFileFor(gameId).writeBytes(bytes)
                                restored++
                            }
                            base == "eeprom.bin" || base.endsWith("_eeprom.bin", ignoreCase = true) -> {
                                eepromFileFor(gameId).writeBytes(bytes)
                                restored++
                            }
                            base == "vram.bin" || base.endsWith(".vram", ignoreCase = true) -> {
                                File(vramDir, "$sid.vram").writeBytes(bytes)
                                restored++
                            }
                        }
                    }
                }
                zis.closeEntry()
            }
        }
        return restored
    }

    /** Clears all persisted save state files (.state, .sav, EEPROM, VRAM) for a single edition/session. */
    fun clearDeviceSavedState(gameId: String) {
        deleteStateBytes(gameId)
        deleteColorSaveFile(gameId)
    }

    /**
     * Packages a complete self-contained ZIP bundle (config, SVG faceplate, ROMs, EEPROM / Color NOR save,
     * Paradise cached device key, live CPU state, and LCD style settings) for streaming over Wear OS
     * ChannelClient or Wi-Fi Direct to paired watches so BOTH classic AND Color Tamagotchis run standalone!
     */
    suspend fun buildWearSyncBundle(
        entry: BrickGameEntry,
        prefs: AppPreferencesState,
        liveStateBytes: ByteArray?
    ): ByteArray = withContext(Dispatchers.IO) {
        val safMap = listSafFiles(prefs.systemFolderUri)
        val rawObj = entry.rawConfigJson
            ?: throw IllegalStateException("Game configuration missing")
        val svgText = readFaceplateSvg(entry, prefs, safMap)
            ?: throw IllegalStateException("SVG faceplate missing")
        val colorDeviceKey = entry.colorDeviceKeyOverride
            ?: rawObj["mask_options"]?.jsonObject?.get("tamaemu_device")?.jsonPrimitive?.content
        val romPath = resolveRomPathForEntry(entry, prefs, safMap, colorDeviceKey)
        val sromPath = entry.soundRomPathRaw?.let {
            resolveBinaryToFilePath(it, prefs.soundRomOverrides[entry.id], safMap)
        }

        val stateBytes = liveStateBytes ?: loadStateBytes(entry.id)
        val eepromFile = eepromFileFor(entry.id)
        val colorSaveFile = colorSaveFileFor(entry.id)

        val hostIp = com.brickemupy.android.wearsync.NetworkMirrorServer.getLocalIpAddresses().firstOrNull()
        val hostPort = com.brickemupy.android.wearsync.NetworkMirrorServer.currentPort()
        val manifestJson = buildJsonObject {
            put("id", JsonPrimitive(entry.id))
            put("fileName", JsonPrimitive(entry.fileName))
            put("displayName", JsonPrimitive(entry.displayName))
            put("core", JsonPrimitive(entry.core))
            if (!colorDeviceKey.isNullOrBlank()) {
                put("colorDeviceKey", JsonPrimitive(colorDeviceKey))
            }
            put("hasRom", JsonPrimitive(romPath != null))
            if (!hostIp.isNullOrBlank()) {
                put("phoneNetworkHost", JsonPrimitive("$hostIp:$hostPort"))
            }
            put("hasSoundRom", JsonPrimitive(sromPath != null))
            put("hasState", JsonPrimitive(stateBytes != null))
            put("hasEeprom", JsonPrimitive(eepromFile.exists()))
            put("fullScreenLcd", JsonPrimitive(prefs.fullScreenLcdMode))
            put("keepColorDisplayAwake", JsonPrimitive(prefs.keepColorDisplayAwake))
            put("lcdStyleJson", JsonPrimitive(json.encodeToString(prefs.lcdStyleFor(entry.id))))
            put("syncedAtMs", JsonPrimitive(System.currentTimeMillis()))
        }.toString()

        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            zos.setLevel(1)
            fun addEntry(name: String, data: ByteArray) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(data)
                zos.closeEntry()
            }
            addEntry("manifest.json", manifestJson.toByteArray(Charsets.UTF_8))
            addEntry("game.brick", rawObj.toString().toByteArray(Charsets.UTF_8))
            addEntry("faceplate.svg", svgText.toByteArray(Charsets.UTF_8))
            if (romPath != null) {
                val rf = File(romPath)
                if (rf.exists() && rf.length() > 0L) {
                    addEntry("rom.bin", rf.readBytes())
                    // Also include cached Paradise device key next to rom.bin so the watch boots instantaneously!
                    val keyFile = File("${rf.absolutePath}.key")
                        .takeIf { it.exists() && it.length() > 0L }
                        ?: rf.parentFile?.let { File(it, "cle-device.txt") }
                            ?.takeIf { it.exists() && it.length() > 0L }
                    if (keyFile != null) {
                        addEntry("rom.bin.key", keyFile.readBytes())
                    }
                }
            }
            if (sromPath != null) {
                val sf = File(sromPath)
                if (sf.exists() && sf.length() > 0L) addEntry("sound.srom", sf.readBytes())
            }
            if (stateBytes != null && stateBytes.isNotEmpty()) {
                addEntry("state.bin", stateBytes)
            }
            if (eepromFile.exists() && eepromFile.length() > 0L) {
                addEntry("eeprom.bin", eepromFile.readBytes())
            }
            if (entry.usesFramebufferEngine && colorSaveFile.exists() && colorSaveFile.length() > 0L) {
                addEntry("tama.sav", colorSaveFile.readBytes())
            }
        }
        baos.toByteArray()
    }

    /**
     * Resolves a stable cache key for the SVG shell/faceplate currently assigned to [entry],
     * honoring per-device shell overrides, edition default shells, and base `.brick` faceplates.
     */
    fun resolveSvgPreviewSpec(entry: BrickGameEntry, shellOverrides: Map<String, String>): String {
        val overrideSpec = shellOverrides[entry.id]
        if (!overrideSpec.isNullOrBlank()) return overrideSpec
        val defaultAsset = entry.defaultShellAssetOverride
            ?: SHELL_DEFAULTS[entry.baseEntryId]?.overrideAssetPath
        if (!defaultAsset.isNullOrBlank()) return "asset:$defaultAsset"
        val fileName = entry.facePathRaw.substringAfterLast('/').substringAfterLast('\\')
        return if (fileName.isNotBlank()) "bundled:$fileName" else ""
    }

    /**
     * Loads the raw SVG XML for [spec] (produced by [resolveSvgPreviewSpec]) on IO for Library previews.
     */
    fun readSvgPreviewXml(spec: String): String? {
        if (spec.isBlank()) return null
        return when {
            spec.startsWith("asset:") -> {
                val rel = spec.removePrefix("asset:")
                runCatching {
                    context.assets.open("$bundledAssetsDir/$rel").bufferedReader().use { it.readText() }
                }.getOrNull()
            }
            spec.startsWith("file:") -> {
                val f = File(spec.removePrefix("file:"))
                if (f.exists()) runCatching { f.readText() }.getOrNull() else null
            }
            spec.startsWith("bundled:") -> {
                val fn = spec.removePrefix("bundled:")
                importedDir.listFiles()?.firstOrNull { it.name.equals(fn, ignoreCase = true) }?.let {
                    return runCatching { it.readText() }.getOrNull()
                }
                findBundledAsset(fn)?.let { assetName ->
                    runCatching {
                        context.assets.open("$bundledAssetsDir/$assetName").bufferedReader().use { it.readText() }
                    }.getOrNull()
                }
            }
            else -> null
        }
    }

    /**
     * Downloads the ROM pack (from user-supplied [customUrl] if non-blank, or the encrypted
     * default pack endpoint), extracts all files preserving folder structure, and runs a smart
     * recursive directory scanner to auto-attach all supported Tamagotchi, Digimon classic,
     * Digimon Color / Pendulum Color ROMs, and the Color BIOS (`internal_rom_221017A.bin`).
     */
    suspend fun downloadAndInstallArchiveRomPack(
        customUrl: String? = null,
        onProgress: (percent: Int, message: String) -> Unit
    ): ArchiveRomPackResult = withContext(Dispatchers.IO) {
        val packDir = File(userRomsDir, "archive_pack").apply { mkdirs() }
        val dmcBiosDir = File(userRomsDir, "dmc_bios").apply { mkdirs() }
        val tmpZip = File(context.cacheDir, "rom_pack_download.tmp")

        val resolvedUrl = customUrl?.trim()?.takeIf { it.isNotEmpty() } ?: resolveDefaultPackEndpoint()
        onProgress(2, "Connecting to ROM pack server…")
        var currentUrl = resolvedUrl
        var conn: HttpURLConnection? = null
        var redirects = 0
        while (redirects < 8) {
            val c = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 25_000
                readTimeout = 45_000
                setRequestProperty("User-Agent", "Emugotchi/3.6.5 (Android)")
            }
            val code = c.responseCode
            if (code in 300..399) {
                val loc = c.getHeaderField("Location")
                c.disconnect()
                if (loc.isNullOrBlank()) throw IllegalStateException("Redirect missing Location header")
                currentUrl = URL(URL(currentUrl), loc).toString()
                redirects++
            } else if (code in 200..299) {
                conn = c
                break
            } else {
                c.disconnect()
                throw IllegalStateException("Server returned HTTP $code")
            }
        }
        val activeConn = conn ?: throw IllegalStateException("Too many redirects downloading ROM pack")

        try {
            val totalBytes = activeConn.contentLengthLong
            var downloaded = 0L
            val buf = ByteArray(32 * 1024)
            BufferedInputStream(activeConn.inputStream).use { inp ->
                FileOutputStream(tmpZip).use { out ->
                    var lastPct = -1
                    while (true) {
                        val n = inp.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        downloaded += n
                        val pct = if (totalBytes > 0L) {
                            ((downloaded * 75L) / totalBytes).toInt().coerceIn(3, 75)
                        } else {
                            (10 + ((downloaded / (1024L * 1024L)).toInt() % 60)).coerceAtMost(74)
                        }
                        if (pct != lastPct) {
                            lastPct = pct
                            val mbDone = downloaded / (1024.0 * 1024.0)
                            val msg = if (totalBytes > 0L) {
                                val mbTot = totalBytes / (1024.0 * 1024.0)
                                String.format("Downloading ROM pack (%.1f / %.1f MB)…", mbDone, mbTot)
                            } else {
                                String.format("Downloading ROM pack (%.1f MB)…", mbDone)
                            }
                            onProgress(pct, msg)
                        }
                    }
                }
            }
        } finally {
            activeConn.disconnect()
        }

        onProgress(77, "Extracting ROM pack…")
        var extracted = 0
        val copyBuf = ByteArray(32 * 1024)
        val packCanonical = packDir.canonicalPath + File.separator
        ZipInputStream(BufferedInputStream(tmpZip.inputStream())).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val rel = entry.name.replace('\\', '/').trimStart('/')
                if (!entry.isDirectory && rel.isNotEmpty() && !rel.contains("..") && !rel.startsWith("__MACOSX/")) {
                    val baseName = rel.substringAfterLast('/').trim()
                    if (baseName.isNotEmpty() && !baseName.startsWith(".")) {
                        val outFile = File(packDir, rel)
                        if (outFile.canonicalPath.startsWith(packCanonical)) {
                            outFile.parentFile?.mkdirs()
                            FileOutputStream(outFile).use { fos ->
                                while (true) {
                                    val r = zis.read(copyBuf)
                                    if (r <= 0) break
                                    fos.write(copyBuf, 0, r)
                                }
                            }
                            extracted++
                            if (extracted % 4 == 0) {
                                val pct = (77 + (extracted.coerceAtMost(120) * 13) / 120).coerceAtMost(90)
                                onProgress(pct, "Extracting ROM pack ($extracted files)…")
                            }
                        }
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        runCatching { tmpZip.delete() }

        onProgress(92, "Scanning directories and attaching ROMs & BIOS…")
        val scanResult = scanAndMatchExtractedDirectory(packDir, dmcBiosDir)
        onProgress(100, "Attached ${scanResult.matchedOverrides.size} devices from $extracted files!")
        ArchiveRomPackResult(
            matchedOverrides = scanResult.matchedOverrides,
            extractedFilesCount = extracted,
            matchedDevicesCount = scanResult.matchedOverrides.size,
            matchedBiosOverrides = scanResult.matchedBiosOverrides
        )
    }

    /**
     * Smart recursive scanner across [rootDir] and all nested subdirectories:
     *  - Detects Color BIOSes (`internal_rom_221017A.bin`, `internal_rom_231024A.bin`, or 64 KiB FNV-1a hash)
     *    and auto-attaches them to all Digimon Color & Digimon Pendulum Color models.
     *  - Matches Tamagotchi, Classic Digimon, Digimon Color (JP/EN), Digimon Pendulum Color,
     *    Devilgotchi, and Tamagotchi Monster ROMs by exact filename, normalized path/name, and binary signature.
     */
    fun scanAndMatchExtractedDirectory(
        rootDir: File,
        dmcBiosDir: File = File(userRomsDir, "dmc_bios").apply { mkdirs() }
    ): ArchiveRomPackResult {
        val overrides = LinkedHashMap<String, String>()
        val biosOverrides = LinkedHashMap<String, String>()
        var dmcBiosPath: String? = null
        var pencBiosPath: String? = null
        var totalFiles = 0

        val allFiles = ArrayList<File>()
        fun walk(dir: File) {
            dir.listFiles()?.sortedBy { it.name.lowercase() }?.forEach { child ->
                if (child.isDirectory) {
                    if (!child.name.startsWith(".") && child.name != "__MACOSX") walk(child)
                } else if (child.isFile && child.length() > 0L) {
                    allFiles.add(child)
                }
            }
        }
        if (rootDir.isDirectory) walk(rootDir)

        for (file in allFiles) {
            totalFiles++
            val nameLower = file.name.lowercase()
            val relPathLower = file.absolutePath.removePrefix(rootDir.absolutePath).replace('\\', '/').lowercase()
            val len = file.length()

            // 1. Detect Digimon Color / Pendulum Color 64 KiB BIOS files
            if (len == 65536L && (nameLower.contains("internal_rom") || nameLower.contains("221017a") || nameLower.contains("231024a") || nameLower.contains("bios"))) {
                val bytes = runCatching { file.readBytes() }.getOrNull()
                val h = if (bytes != null) DmcColorCore.fnv1a32(bytes) else 0L
                if (nameLower.contains("221017a") || h == 0x49CACAD7L) {
                    val dest = File(dmcBiosDir, "internal_rom_221017A.bin")
                    runCatching { file.copyTo(dest, overwrite = true) }
                    dmcBiosPath = dest.absolutePath
                    continue
                }
                if (nameLower.contains("231024a") || h == 0xEC200594L) {
                    val dest = File(dmcBiosDir, "internal_rom_231024A.bin")
                    runCatching { file.copyTo(dest, overwrite = true) }
                    pencBiosPath = dest.absolutePath
                    continue
                }
            }

            // 2. Direct & normalized filename match
            var targets = matchArchiveRomFilename(file.name)

            // 3. Path-aware / binary-signature fallback for arbitrarily nested or renamed ROMs
            if (targets.isEmpty() && (nameLower.endsWith(".bin") || nameLower.endsWith(".rom") || nameLower.endsWith(".tnx"))) {
                targets = matchRomByContentAndPath(file, relPathLower)
            }

            // 4. Tama-Go Gotchi Figure ROM detection (copy into tamago_figures for one-tap attach/swap)
            if (targets.isEmpty() && isTamaGoFigureCandidate(nameLower, relPathLower, len, file)) {
                val dest = File(tamaGoFiguresDir, file.name)
                runCatching { file.copyTo(dest, overwrite = true) }
                continue
            }

            for (gameId in targets) {
                if (!overrides.containsKey(gameId)) {
                    overrides[gameId] = file.absolutePath
                }
            }
        }

        // Auto-attach detected BIOS (`internal_rom_221017A.bin` / `231024A`) to ALL Digimon Color & Pendulum Color models
        val defaultDmcBios = dmcBiosPath ?: pencBiosPath
        val defaultPencBios = pencBiosPath ?: dmcBiosPath
        if (defaultDmcBios != null) {
            for (id in ALL_DIGIMON_COLOR_IDS) biosOverrides[id] = defaultDmcBios
        }
        if (defaultPencBios != null) {
            for (id in ALL_DIGIMON_PENC_IDS) biosOverrides[id] = defaultPencBios
        }

        return ArchiveRomPackResult(
            matchedOverrides = overrides,
            extractedFilesCount = totalFiles,
            matchedDevicesCount = overrides.size,
            matchedBiosOverrides = biosOverrides
        )
    }

    private fun matchRomByContentAndPath(file: File, relPathLower: String): List<String> {
        val len = file.length()
        if (MonsterRomCore.isMonsterRomFile(file)) {
            return listOf(ID_MONSTER)
        }
        // Check first 64 KiB header / magic / FNV-1a fingerprint
        val prefixLen = minOf(len, 65536L).toInt()
        val prefix = runCatching {
            file.inputStream().use { inp ->
                val buf = ByteArray(prefixLen)
                var off = 0
                while (off < prefixLen) {
                    val r = inp.read(buf, off, prefixLen - off)
                    if (r <= 0) break
                    off += r
                }
                if (off == prefixLen) buf else buf.copyOf(off)
            }
        }.getOrNull() ?: return emptyList()

        if (DevilgotchiCore.isTnx9Container(prefix)) {
            return listOf(ID_DEVILGOTCHI)
        }

        // 8 MiB Digimon Color / Digimon Pendulum Color ROM FNV-1a prefix matching (supports JP & EN patches!)
        if (len == 8L * 1024L * 1024L && prefix.size == 65536) {
            val fp = DmcColorCore.fnv1a32(prefix, 0, 65536)
            val isEn = relPathLower.contains("english") || relPathLower.contains("_en") ||
                relPathLower.contains("-en") || relPathLower.contains("(en)") ||
                relPathLower.contains("en.bin") || relPathLower.contains("patch")
            return when (fp) {
                0xC0F1C9A2L -> listOf(if (isEn) "${ID_DIGIMON_COLOR}__v1_en" else ID_DIGIMON_COLOR)
                0xE05F1C5CL -> listOf(if (isEn) "${ID_DIGIMON_COLOR}__v2_en" else "${ID_DIGIMON_COLOR}__v2_jp")
                0x868E0002L -> listOf(if (isEn) "${ID_DIGIMON_COLOR}__v3_en" else "${ID_DIGIMON_COLOR}__v3_jp")
                0x685E8449L -> listOf("${ID_DIGIMON_COLOR}__v3_en") // V3 EN patch fingerprint
                0xE42B880BL -> listOf(if (isEn) "${ID_DIGIMON_COLOR}__v4_en" else "${ID_DIGIMON_COLOR}__v4_jp")
                0xC2B6A9ABL -> listOf(if (isEn) "${ID_DIGIMON_COLOR}__v5_en" else "${ID_DIGIMON_COLOR}__v5_jp")
                0x7EC74954L -> listOf(if (isEn) "${ID_DIGIMON_COLOR}__mh_en" else "${ID_DIGIMON_COLOR}__mh_jp")
                0x2E3AC192L -> listOf(if (isEn) "${ID_DIGIMON_COLOR}__godzilla_en" else "${ID_DIGIMON_COLOR}__godzilla_jp")
                0x9D67AB38L -> listOf(ID_DIGIMON_PENC) // Ver.1 Nature Spirits
                0x7EB0E6E3L -> listOf("${ID_DIGIMON_PENC}__v2")
                0xD6171AA0L -> listOf("${ID_DIGIMON_PENC}__v3")
                0x0588B694L -> listOf("${ID_DIGIMON_PENC}__v4")
                0xD475AFADL -> listOf("${ID_DIGIMON_PENC}__v5")
                0x004B3989L -> listOf("${ID_DIGIMON_PENC}__v6")
                0x8B67F6FBL -> listOf("${ID_DIGIMON_PENC}__v7")
                0x271AF257L -> listOf("${ID_DIGIMON_PENC}__godzilla")
                else -> emptyList()
            }
        }

        // Folder-context fallback (e.g. `digimon/v2.bin` or `yasashii/en.bin`)
        val combined = relPathLower.replace('/', '_')
        return matchArchiveRomFilename(combined)
    }

    /**
     * Exports ALL save states (`states/`), EEPROM saves (`saves/`), Color/T7/Smart/Paradise flash
     * saves (`tamaemu_saves/`), VRAM snapshots (`vram_snapshots/`), and custom multi-sessions
     * (`custom_sessions.json`) into a single portable ZIP archive via SAF.
     */
    suspend fun exportAllSavesZip(
        targetUri: Uri,
        prefs: AppPreferencesState
    ): Int = withContext(Dispatchers.IO) {
        val os = context.contentResolver.openOutputStream(targetUri)
            ?: throw IllegalStateException("Could not open backup destination for writing")
        var count = 0
        os.use { rawOut ->
            ZipOutputStream(rawOut).use { zos ->
                fun addDir(dir: File, prefix: String) {
                    dir.listFiles()?.forEach { f ->
                        if (f.isFile && f.length() > 0L) {
                            zos.putNextEntry(ZipEntry("$prefix/${f.name}"))
                            f.inputStream().use { it.copyTo(zos) }
                            zos.closeEntry()
                            count++
                        }
                    }
                }
                addDir(statesDir, "states")
                addDir(savesDir, "saves")
                addDir(tamaSavesDir, "tamaemu_saves")
                addDir(vramDir, "vram_snapshots")

                val metaJson = buildJsonObject {
                    put("app", JsonPrimitive("Emugotchi"))
                    put("version", JsonPrimitive("3.6.5"))
                    put("exportedAtMs", JsonPrimitive(System.currentTimeMillis()))
                    put("filesCount", JsonPrimitive(count))
                }.toString()
                zos.putNextEntry(ZipEntry("backup_meta.json"))
                zos.write(metaJson.toByteArray(Charsets.UTF_8))
                zos.closeEntry()

                if (prefs.customSessions.isNotEmpty()) {
                    zos.putNextEntry(ZipEntry("custom_sessions.json"))
                    zos.write(json.encodeToString(prefs.customSessions).toByteArray(Charsets.UTF_8))
                    zos.closeEntry()
                }
            }
        }
        count
    }

    /**
     * Restores save states, EEPROMs, Color flash saves, VRAM snapshots, and custom sessions from an
     * Emugotchi save backup ZIP archive (safe against path traversal).
     */
    suspend fun importAllSavesZip(sourceUri: Uri): SaveBackupImportResult = withContext(Dispatchers.IO) {
        val ins = context.contentResolver.openInputStream(sourceUri)
            ?: throw IllegalStateException("Could not open save backup file")
        var restored = 0
        var sessions: List<CustomTamaSession> = emptyList()
        ins.use { rawIn ->
            ZipInputStream(BufferedInputStream(rawIn)).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    val name = entry.name.replace('\\', '/').trimStart('/')
                    if (!entry.isDirectory && !name.contains("..")) {
                        when {
                            name == "custom_sessions.json" -> {
                                val text = zis.readBytes().toString(Charsets.UTF_8)
                                sessions = runCatching {
                                    json.decodeFromString<List<CustomTamaSession>>(text)
                                }.getOrDefault(emptyList())
                            }
                            name.startsWith("states/") -> {
                                val fn = name.substringAfter("states/").substringAfterLast('/')
                                if (fn.isNotBlank()) {
                                    File(statesDir, fn).writeBytes(zis.readBytes())
                                    restored++
                                }
                            }
                            name.startsWith("saves/") -> {
                                val fn = name.substringAfter("saves/").substringAfterLast('/')
                                if (fn.isNotBlank()) {
                                    File(savesDir, fn).writeBytes(zis.readBytes())
                                    restored++
                                }
                            }
                            name.startsWith("tamaemu_saves/") -> {
                                val fn = name.substringAfter("tamaemu_saves/").substringAfterLast('/')
                                if (fn.isNotBlank()) {
                                    File(tamaSavesDir, fn).writeBytes(zis.readBytes())
                                    restored++
                                }
                            }
                            name.startsWith("vram_snapshots/") -> {
                                val fn = name.substringAfter("vram_snapshots/").substringAfterLast('/')
                                if (fn.isNotBlank()) {
                                    File(vramDir, fn).writeBytes(zis.readBytes())
                                    restored++
                                }
                            }
                        }
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
        }
        SaveBackupImportResult(restoredFilesCount = restored, restoredCustomSessions = sessions)
    }
}

class MissingRomException(
    val gameEntry: BrickGameEntry,
    val missingFileName: String
) : Exception("ROM file required: $missingFileName")
