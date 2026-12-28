#!/usr/bin/env python3
"""
Standalone Tamagotchi Monster (Devilgotchi Color) External ROM Builder.

Compiles the Kotlin port (`src/MonsterCartridgeEntry.kt`) into Dalvik DEX bytecode
and packs all compiled Monster rules, animation timelines, indexed RGB565 game sprites,
and 26 MIDI audio tracks into a single self-contained loadable `.bin` ROM file
(`TamagotchiMonster.bin`) using the `MSTR` container format.

Zero Monster code or assets are placed inside `android/app`.
"""
import glob
import os
import shutil
import struct
import subprocess
import sys
import tempfile
import zipfile
import zlib
from pathlib import Path

MONSTER_RECOMP = Path(r"C:\Users\pizza\Downloads\Monster-Recomp\Windows-C-Source")
RESEARCH_DIR = MONSTER_RECOMP / "research" / "monster"
FIXTURES_DIR = MONSTER_RECOMP / "local-fixtures" / "monster-reusable-assets"

REPO_ROOT = Path(__file__).resolve().parents[2]
BUILDER_DIR = Path(__file__).resolve().parent
CONTRACT_KT = REPO_ROOT / "android/app/src/main/java/com/brickemupy/android/cores/monster/MonsterRomCartridge.kt"
ENTRY_KT = BUILDER_DIR / "src/MonsterCartridgeEntry.kt"
OUTPUT_BIN = REPO_ROOT / "TamagotchiMonster.bin"

JAVA_HOME = Path(r"C:\Users\pizza\oneos-build\jdk21")
ANDROID_SDK = Path(r"C:\Users\pizza\oneos-build\android-sdk")
D8_BAT = ANDROID_SDK / "build-tools/36.0.0/d8.bat"

SOUNDS = (
    'title', 'reset', 'open1', 'open2', 'birth', 'meta', 'button', 'call',
    'trick1', 'trick2', 'g_start', 'g_suc', 'g_fai', 'joy', 'angry', 'badend',
    'goodend1', 'goodend2', 'h_shake', 'god', 'angel', 'radio', 'rain',
    'hanabi1', 'hanabi2', 'snow'
)

sys.path.insert(0, str(RESEARCH_DIR))
from compile_rules import compile_text  # noqa: E402
from build_art import decode_png        # noqa: E402


def find_gradle_jar(pattern: str) -> Path:
    matches = glob.glob(pattern, recursive=True)
    if not matches:
        raise FileNotFoundError(f"Could not locate JAR matching {pattern}")
    return Path(matches[0])


def build_resource_blob() -> bytes:
    buf = bytearray()

    # 1. Compile 61 scripts from monster.rules
    rules_text = (RESEARCH_DIR / "rules/monster.rules").read_text(encoding="utf-8")
    scripts, _ = compile_text(rules_text)
    buf += struct.pack(">H", len(scripts))
    for sc in scripts:
        buf += struct.pack(">I", len(sc))
        buf += sc

    # 2. Animation bank
    anim = (FIXTURES_DIR / "original/animation-bank.bin").read_bytes()
    buf += struct.pack(">I", len(anim))
    buf += anim

    # 3. Game images (slots 0..377; omit unused J2ME bezel slots 70..77)
    game_img_dir = FIXTURES_DIR / "images/game"
    decoded = []
    for slot in range(378):
        if 70 <= slot <= 77:
            continue  # J2ME phone shell frames stripped in screen+icons-only mode
        p = game_img_dir / f"slot-{slot:03d}.png"
        if not p.is_file():
            continue
        im = decode_png(p.read_bytes())
        decoded.append((slot, im))

    buf += struct.pack(">H", len(decoded))
    for slot, im in decoded:
        buf += struct.pack(
            ">HHHBHH",
            slot,
            im["width"],
            im["height"],
            im["bits"],
            im["stride"],
            len(im["palette"]),
        )
        for rgb565 in im["palette"]:
            buf += struct.pack(">H", rgb565)
        buf += struct.pack(">H", len(im["opaque"]))
        buf += im["opaque"]
        buf += struct.pack(">I", len(im["indices"]))
        buf += im["indices"]

    # 4. 26 MIDI audio tracks
    audio_dir = FIXTURES_DIR / "audio"
    buf += struct.pack(">H", len(SOUNDS))
    for name in SOUNDS:
        data = (audio_dir / f"{name}.mid").read_bytes()
        buf += struct.pack(">I", len(data))
        buf += data

    return bytes(buf)


def compile_kotlin_to_dex() -> bytes:
    gradle_cache = Path(os.path.expanduser("~")) / ".gradle/caches/modules-2/files-2.1"
    compiler_jar = find_gradle_jar(str(gradle_cache / "org.jetbrains.kotlin/kotlin-compiler-embeddable/2.4.21/**/kotlin-compiler-embeddable-2.4.21.jar"))
    stdlib_jar = find_gradle_jar(str(gradle_cache / "org.jetbrains.kotlin/kotlin-stdlib/2.4.21/**/kotlin-stdlib-2.4.21.jar"))
    extra_cp = [str(compiler_jar), str(stdlib_jar)]
    for pat in (
        "org.jetbrains.kotlin/kotlin-reflect/**/kotlin-reflect-*.jar",
        "org.jetbrains.kotlin/kotlin-script-runtime/**/kotlin-script-runtime-*.jar",
        "org.jetbrains.kotlinx/kotlinx-coroutines-core-jvm/**/kotlinx-coroutines-core-jvm-*.jar",
        "org.jetbrains.intellij.deps/trove4j/**/trove4j-*.jar",
        "org.jetbrains/annotations/**/annotations-*.jar",
    ):
        found = glob.glob(str(gradle_cache / pat), recursive=True)
        if found:
            extra_cp.append(found[-1])
    android_jar = next(iter(sorted((ANDROID_SDK / "platforms").glob("android-*/android.jar"))), None)
    if android_jar is None:
        raise FileNotFoundError("android.jar not found in ANDROID_SDK/platforms")

    with tempfile.TemporaryDirectory(prefix="monster_rom_") as td:
        td_path = Path(td)
        raw_jar = td_path / "monster_raw.jar"
        stripped_jar = td_path / "monster_stripped.jar"
        dex_dir = td_path / "dex"
        dex_dir.mkdir()

        java_exe = JAVA_HOME / "bin/java.exe"
        cmd_kt = [
            str(java_exe),
            "-cp", ";".join(extra_cp),
            "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
            "-jvm-target", "17",
            "-no-stdlib",
            "-classpath", f"{stdlib_jar};{android_jar}",
            "-d", str(raw_jar),
            str(CONTRACT_KT),
            str(ENTRY_KT),
        ]
        print("Compiling Monster Kotlin ROM...")
        res = subprocess.run(cmd_kt, capture_output=True, text=True)
        if res.returncode != 0:
            print(res.stdout)
            print(res.stderr, file=sys.stderr)
            raise RuntimeError(f"kotlinc failed with code {res.returncode}")

        # Strip host contract interface class so DEX resolves it from host APK classloader
        with zipfile.ZipFile(raw_jar, "r") as zin, zipfile.ZipFile(stripped_jar, "w") as zout:
            for item in zin.infolist():
                if item.filename.endswith("MonsterRomCartridge.class"):
                    continue
                zout.writestr(item, zin.read(item.filename))

        print("Converting JAR to Dalvik DEX via d8...")
        env = os.environ.copy()
        env["JAVA_HOME"] = str(JAVA_HOME)
        cmd_d8 = [
            "cmd.exe", "/c", str(D8_BAT),
            "--release",
            "--min-api", "26",
            "--lib", str(android_jar),
            "--lib", str(stdlib_jar),
            "--output", str(dex_dir),
            str(stripped_jar),
        ]
        res2 = subprocess.run(cmd_d8, env=env, capture_output=True, text=True)
        if res2.returncode != 0:
            print(res2.stdout)
            print(res2.stderr, file=sys.stderr)
            raise RuntimeError(f"d8 failed with code {res2.returncode}")

        return (dex_dir / "classes.dex").read_bytes()


def main():
    dex_bytes = compile_kotlin_to_dex()
    res_bytes = build_resource_blob()
    entry_name = b"com.emugotchi.monster.rom.MonsterCartridgeEntry"

    payload = bytearray()
    payload += b"MSTR"
    payload += struct.pack(">I", 1)  # format version
    payload += struct.pack(">I", len(entry_name))
    payload += entry_name
    payload += struct.pack(">I", len(dex_bytes))
    payload += dex_bytes
    payload += struct.pack(">I", len(res_bytes))
    payload += res_bytes

    crc = zlib.crc32(payload) & 0xFFFFFFFF
    payload += struct.pack(">I", crc)

    OUTPUT_BIN.write_bytes(payload)
    print(f"Built {OUTPUT_BIN}: {len(payload):,} bytes (DEX={len(dex_bytes):,}, RES={len(res_bytes):,}, CRC32={crc:08X})")


if __name__ == "__main__":
    main()
