# Emugotchi (An ALL-IN-1 Tamagotchi & Digimon Emulator for Android & Wear OS + Various BrickEmuPy supported brick games)

**Emugotchi supports ALL generations of currently dumped Tamagotchi (Vintage/Connection), Tanagotchi Color, Digimon, and Digimon Color/Pendulum Color devices.**

**Emugotchi** is a native Android and Wear OS handheld LCD & virtual pet emulator powered by **100% pure-Kotlin (ART)** emulation cores ported from [azya52/BrickEmuPy](https://github.com/azya52/BrickEmuPy), [maragotchi/tamaemu](https://github.com/maragotchi/tamaemu) (`S1C33`), [maragotchi/tamacube](https://github.com/maragotchi/tamacube) (`Pix`, `Tama-Go`, `Friends`), [WavieGotchi/TamaNest](https://github.com/WavieGotchi/TamaNest) (`M!x`, `4U/4U+ NFC/BUMP/Touch Card`, `Devilgotchi`, `Digimon Color`, `Digimon Pendulum Color`), [TryTheSauceBoss/tamagotchi-libretro](https://github.com/TryTheSauceBoss/tamagotchi-libretro) (`Smart` u'nSP 2.0, `ON/Meets` IR), [oreo-fox/nijiiro-egg](https://github.com/oreo-fox/nijiiro-egg) (`GPBT03` ARM926 — Tamagotchi ON / Meets), and [infinition/capybara](https://github.com/infinition/capybara) (`SONIX_CM3` Cortex-M3 — Tamagotchi Paradise). Built with a **Material 3 Expressive** interface, **140+ switchable vector device shells**, **Dual-Device Concurrent Emulation & Virtual Linking** (side-by-side on foldables/tablets in landscape), **Tamagotchi P's Virtual Deco Pierce (VDP)**, **4U/4U+ NFC, BUMP & Touch Card Support**, **First-Run Setup Wizard with Smart ROM Pack Auto-Installer & Custom URL Changer**, **Portable Save Backup Export/Restore**, **real-time Home Screen Widgets** (including **Frameless SVG Controls** with live audio), an **integrated Wear OS companion app**, and a **live interactive WFF Watch Face**.

> **⚠️ Known Issues in v3.5.3:**
> </br></br><strike> - **Color-series bugs & slowdowns: All Color Tamagotchi models currently run slow and have bugs in this release. The attempted Plus Color ↔ iD / iD L IR timing fix may be contributing to the color-series lag, and it currently did not have the intended effect of fixing +Color ↔ iD connections. Only color-series performance optimizations are planned for the next build; </strike>
</br>Apparently the lag was only present in the app-debug.apk, app-release seems fine. IR linking fixes are now planned for a future update. 
</br></br>-Tamagotchi Pix: Now booting (Wave 2 & Pix Party, rebased on tamacube), need to add top button support to get past setup.
</br></br>-Tamagotchi Paradise: The v3.5.2 boot regression is resolved, though performance needs improvment.
</br></br>-4U / 4U+ NFC: Still in development and Touch Spot working in this build, device connection is not.
</br></br>-Tamagotchi Monster button controls aren't initalizing reliably, if you attempt to interact during hatching or before the first attention call completes, they will interrupt the attention call or hatching sounds, make their beep, but not illuminate an icon or open the clock, Wait for the Devil to hatch, complete its first attention call, and move around the screen for a few seconds and they will work normally. (Devilgotchi b/w is unaffected).
</br></br>-Tama-Go and Tamagotchi Friends freeze when pressing buttons, emulation speed and sound fixed.
>
<p align="center">
  <img src="docs/screenshots/tamagotchi-umino.png" width="215" alt="Tamagotchi Umino on Emugotchi Android" />
  <img src="docs/screenshots/tamagotchi-uratama.png" width="215" alt="Tamagotchi Uratama with custom LCD ink and floating controls" />
  <img src="docs/screenshots/tamagotchi-yasashii.png" width="215" alt="Tamagotchi Yasashii on Emugotchi Android" />
  <img src="docs/screenshots/wearos-clock-sync.png" width="215" alt="Device Clock Sync and Wear OS Watch Companion settings" />
</p>

## What's New in v3.5.3

- **New Device Support**:
  - **Devilgotchi** (`TNX9` / `E0C6200`, ported from `WavieGotchi/TamaNest`): Full Devilgotchi emulation running on Devil shells under the **Devilgotchi** Library section.
  - **Tamagotchi Monster (Devilgotchi Color English)**: Standalone external single-ROM (`.bin`) runtime loader under the **Devilgotchi** dropdown — skips the start screen straight into gameplay, displays only the game screen and status icons on Devil shells, and maps Devil shell buttons directly to game controls.
  - **Digimon Color & Digimon Pendulum Color** (ported from `WavieGotchi/TamaNest`): Added **Digimon Color** (V1–V5, Monster Hunter, Godzilla — JP & EN) and **Digimon Pendulum Color** (V1–V7, Godzilla) with ST7735 96×96 color LCD, GPCE4/u'nSP 2.0 emulation, audio, shake/link support, RTC sync, and automatic BIOS (`internal_rom_221017A.bin`) attachment.
  - **Tamagotchi Yasashii (EN)**: Added English-patched Yasashii entry to the Library and smart ROM scanner.
- **Core Rebases, Fixes & Connectivity**:
  - **Pix, Tama-Go & Friends Rebased on TamaCube**: Replaced with fresh Kotlin ports from `maragotchi/tamacube`. **Tamagotchi Pix is now booting** (Wave 2 & Pix Party; unsupported Wave 1 removed from the Library). *(Note: all Color Tamagotchi models currently run slow and have bugs that will be fixed in the next update.)*
  - **Tamagotchi Paradise Fixed**: Resolved the v3.5.2 XIP base regression so Paradise boots and operates normally again *(runs slow like other color models; optimization coming in the next update)*.
  - **4U / 4U+ NFC, BUMP & Touch Card Support**: Ported `TC01` Touch Card APDU, raw NDEF NFC-DEP/LLCP SNEP, and native BUMP support from `WavieGotchi/TamaNest`, with an in-app 4U NFC panel and card picker.
  - **Plus Color ↔ iD / iD L Cross-Device IR Timing Normalization**: Normalized IR signal timestamps across the `20.0 MHz` (+C) and `18.432 MHz` (iD/iD L) clock domains onto a shared microsecond timeline with finer dual-link lockstep slices.
- **Library, Shells & Smart ROM Pack Downloader**:
  - **140+ Vector SVG Shells & Unified Digimon Tile Grid**: Imported 53 new SVG shells (M!x, Pix, Smart, Tama-Go, Friends, Devilgotchi, Santaclautch, Hexagontchi, Paradise, TamaOtch), removed all placeholder SVGs, verified Tamagotchi Smart button/touch mappings, and updated the **Digimon** section to use the same animated SVG tile layout as Tamagotchi.
  - **Shell Rendering Fixes**: Matched new Umino shell icons to the default Umino shell, attempted to fix TamaOtch icons beyond Status failing to activate, and restored the missing visual rendering of the top-middle and top-right buttons across all Yasashii shells.
  - **Smart Recursive ROM/BIOS Scanner & Custom ROM Pack URL Changer**: Updated default ROM pack delivery, added a **Custom ROM Pack URL** override field in both the First-Run Setup Wizard and fallback settings, and added smart recursive archive scanning that auto-attaches all Tamagotchi, classic Digimon, Digimon Color / Pendulum Color ROMs, and the Color BIOS (`internal_rom_221017A.bin`).

---

## Installation (APK)

### 1. Install on Android Phone or Tablet
1. Download the latest signed APK:
   - **[Emugotchi-Android-v3.5.3-signed.apk](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-Android-v3.5.3-signed.apk)** *(includes the embedded Wear OS companion app & Watch Face — installs cleanly over previous releases)*
   - Verification checksums: **[SHA256SUMS.txt](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/SHA256SUMS.txt)**
2. Open the downloaded `.apk` file on your Android device.
3. If prompted, allow **Install unknown apps** for your browser or file manager, then tap **Install**.
4. Open **Emugotchi** and follow the quick **First-Run Setup Wizard** to configure background running, notifications, color screen keep-awake, and ROM setup (including an optional custom ROM pack URL override).

### 2. Install the Wear OS Companion App & Watch Face on Your Watch
Because Emugotchi is distributed directly as an APK rather than through Google Play, the phone app includes a built-in **Direct Wireless ADB Installer**:
1. Open **Emugotchi** on your phone and go to the **Controls** tab → **Wear OS Watch Companion**.
2. Tap **Direct Install to Watch (Wireless ADB)** and follow the 3-step on-screen wizard:
   - Connect your watch and phone to the same Wi-Fi network.
   - On your watch, unlock **Developer options** (*Settings → About watch → Software info → tap Build number 7 times*), then enable **ADB debugging** and **Wireless debugging**.
   - Tap **Pair new device** on your watch, enter (or auto-scan) the IP, Pairing Port, and 6-digit Pairing Code, then enter the main Wireless debugging Connection Port to push, install, and launch both the **Emugotchi** Wear OS app and **Emugotchi Live** Watch Face directly on your watch.
3. By default, the watch launches in **Live Phone Mirror** mode, or you can switch to **Standalone Watch** mode in the watch menu to play synced Classic & Color ROMs offline from local watch storage.

*(Prefer manual sideloading? You can also download the standalone **[Emugotchi-WearOS-v3.5.3-signed.apk](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WearOS-v3.5.3-signed.apk)** and **[Emugotchi-WatchFace-v3.5.3-signed.apk](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WatchFace-v3.5.3-signed.apk)** directly.)*

### 3. Add a Live Home Screen Widget
1. Long-press an empty space on your Android home screen and open **Widgets**.
2. Drag **Emugotchi Handheld** onto your home screen.
3. Pick any loaded/playable ROM from the selector, toggle **Frameless SVG Controls** (for direct SVG button taps with no frame) and **Live Widget Sound**, then tap **Place Live Device on Home Screen**.

---

## Loading External ROMs (Tamagotchi & Other Virtual Pets)

Several handhelds (such as Classic & Color Tamagotchi, Tamagotchi Monster, Digimon, Digimon Color / Pendulum Color, Zelda Game Watch, and Super Mario Bros. Game Watch) are distributed **without** copyrighted ROM dumps.

> **Tip:** The **First-Run Setup Wizard** (or **Controls → Download Tamagotchi ROM Pack**) can automatically download, extract, and recursively scan/attach your ROMs and BIOSes — or you can enter a custom ROM pack URL at any time.

Once you have a ROM file (`.bin` / `.srom`) or custom `.brick` package on your phone:
1. Open the **Library** tab in Emugotchi.
2. Tap any handheld marked **Needs ROM** (or tap the **Change ROM** button on any playable card) to attach or swap its `.bin` file directly via Android's system file selector, **or** tap **Link Folder** to grant access to a whole folder of ROM dumps and `.brick` configs at once.

---

## List of Emulated Handheld Games

* **Tamagotchi (Chronological Order)**
  * Tamagotchi P1 Japanese, 1996 (Kotlin E0C6200) *(default first-run device)*
  * Tamagotchi P1, 1997 (Kotlin E0C6200)
  * Tamagotchi P2, 1997 (Kotlin E0C6200)
  * Tamagotchi Mothra, 1997 (Kotlin E0C6200)
  * Tamagotchi Angel, 1997 (Kotlin E0C6200)
  * Tamagotchi Genjintch, 1997 (Kotlin E0C6200)
  * Tamagotchi Morino, 1998 (Kotlin E0C6200)
  * Tamagotchi Umino, 1998 (Kotlin E0C6200)
  * Tamagotchi Yasashii / Yasashii (EN), 1998 (Kotlin E0C6200)
  * **Devilgotchi**, 1998 (Kotlin TamaNest TNX9 / E0C6200)
  * **Tamagotchi Monster (Devilgotchi Color)** (External standalone `.bin` ROM cartridge runtime on Devil shells)
  * Tamagotchi Santaclautch, 1998 (Kotlin E0C6200 TNX128)
  * Tamagotchi TamaOtch, 1998 (Kotlin E0C6200)
  * Tamagotchi Connection V3 / Connection V3 (US), 2006 (Kotlin SPLB32 + IR Link)
  * Tamagotchi Uratama, 2006 (Kotlin SPLB32 + IR Link + `#2F857C` teal pixels)
  * **Tamagotchi Plus Color / Hexagontchi**, 2008–2009 (Kotlin S1C33 Color + IR Link)
  * **Tamagotchi iD / Lovely Melody**, 2009–2010 (Kotlin S1C33 Color + IR Link)
  * **TamaTown Tama-Go**, 2010 (Kotlin TamaCube T7 6502 4-Shade LCD)
  * **Tamagotchi iD L / 15th Anniversary / Princess Spacy**, 2011–2012 (Kotlin S1C33 Color + IR Link)
  * **Tamagotchi P's**, 2012 (Kotlin S1C33 Color + VDP + IR Link)
  * **Tamagotchi Friends**, 2013 (Kotlin TamaCube T7 6502 4-Shade LCD + NFC/BUMP Link)
  * **Tamagotchi 4U / 4U+**, 2014–2015 (Kotlin S1C33 Color + NFC, BUMP & Touch Card)
  * **Tamagotchi M!x** (Dream V1/V2, Spacey, Melody, Sanrio, Gift, 20th Anniv.), 2016–2017 (Kotlin S1C33L27 Color + IR Link with M!x & ON/Meets)
  * Tamagotchi Mini 2017 (GPL191X)
  * **Tamagotchi ON / Meets** (Magic, Fairy, Fantasy, Pastel, Sanrio, Sweets, Wonder Garden), 2018–2020 (Kotlin GPBT03 ARM926 Color + IR Link with ON/Meets & M!x)
  * **Tamagotchi Pix** (Wave 2, Party), 2021–2022 (Kotlin TamaCube Sonix Cortex-M3 Color — **now booting**)
  * **Tamagotchi Smart** (Japanese, English, NiziU Ver.), 2021 (Kotlin u'nSP 2.0 + GPL951 Touch Screen + Sound Link)
  * **Tamagotchi Paradise** (Land, Water, Sky, Jade Forest, Tropical, Glacier, Neon Planets), 2025 (Kotlin Sonix Cortex-M3 Color + Swipe Zoom Dial + UART Link — **fixed in v3.5.3**)
* **Digimon & Other Virtual Pets**
  * **Digimon Color** — V1–V5, Monster Hunter, Godzilla (JP & EN; Kotlin TamaNest GPCE4 / u'nSP 2.0 + ST7735)
  * **Digimon Pendulum Color** — V1–V7, Godzilla (Kotlin TamaNest GPCE4 / u'nSP 2.0 + ST7735 + Shake)
  * Digimon Ver. 1JA / 1JB / 1ES / 2J / 3J / 4J (Kotlin E0C6200 + 2-Pin Link)
  * D-Power Digivice EU 1.01, 2001 (SPL61X), D-Tector Digivice US 2.00, 2002 (GPL191X)
  * Nikko virtual pet, Pocket Pikachu, Mickey Deluxe, Apollo 2-in-1 / Prince & Princess / 8-in-1, Elfin Twins, Pocket Puppy, Big Cat 9-in-1, Super Gyaoppi 9-in-1, Hitorikko Chicken & Dinosaur, Mini Pets 8-in-1
* **Brick Games & Other Classic LCD Handhelds**
  * Brick Game E-23 PLUS MARK II 96-in-1 (Kotlin HT943), E-88, E-S88, E-33, GA888, Stack Challenge, Keychain 55-in-1 (Kotlin HT943), GA-878, Micon KC-32, Apollo 126-in-1 / 18-in-1, McDonald's Chicken Nugget, Zelda Game Watch, Super Mario Bros. Game Watch, and 25+ classic 1980s–1990s LCD handhelds.

---

## Credits & Licenses

- Original classic handheld CPU cores, peripherals, and SVG assets: [azya52/BrickEmuPy](https://github.com/azya52/BrickEmuPy).
- Color Series Tamagotchi (S1C33) emulation architecture: [maragotchi/tamaemu](https://github.com/maragotchi/tamaemu) (GPL-3.0).
- Tamagotchi Pix, Tama-Go, and Friends emulation architecture: [maragotchi/tamacube](https://github.com/maragotchi/tamacube).
- Tamagotchi M!x, 4U/4U+ NFC/BUMP/Touch Card, Devilgotchi, Digimon Color, and Digimon Pendulum Color emulation architecture: [WavieGotchi/TamaNest](https://github.com/WavieGotchi/TamaNest).
- Tamagotchi Smart (u'nSP 2.0 / GPL951) and ON/Meets IR emulation architecture: [TryTheSauceBoss/tamagotchi-libretro](https://github.com/TryTheSauceBoss/tamagotchi-libretro) (GPL-3.0).
- Tamagotchi ON / Meets (GPBT03 / ARM926) emulation architecture: [oreo-fox/nijiiro-egg](https://github.com/oreo-fox/nijiiro-egg).
- Tamagotchi Paradise (Sonix SNC73410 Cortex-M3) emulation architecture: [infinition/capybara](https://github.com/infinition/capybara).
