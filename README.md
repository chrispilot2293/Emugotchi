# Emugotchi (An ALL-IN-1 Tamagotchi & Digimon Emulator for Android & Wear OS + Various BrickEmuPy supported brick games)

**Emugotchi supports ALL generations of currently dumped Tamagotchi (Vintage/Connection), Tamagotchi Color, Digimon, and Digimon Color/Pendulum Color devices.**

**Emugotchi** is a native Android and Wear OS handheld LCD & virtual pet emulator powered by **100% pure-Kotlin (ART)** emulation cores ported from [azya52/BrickEmuPy](https://github.com/azya52/BrickEmuPy), [maragotchi/tamaemu](https://github.com/maragotchi/tamaemu) (`S1C33`), [maragotchi/tamacube](https://github.com/maragotchi/tamacube) (`Pix`, `Tama-Go`, `Friends`), [WavieGotchi/TamaNest](https://github.com/WavieGotchi/TamaNest) (`M!x`, `4U/4U+ NFC/BUMP/Touch Card`, `Devilgotchi`, `Digimon Color`, `Digimon Pendulum Color`), [TryTheSauceBoss/tamagotchi-libretro](https://github.com/TryTheSauceBoss/tamagotchi-libretro) (`Smart` u'nSP 2.0, `ON/Meets` IR), [oreo-fox/nijiiro-egg](https://github.com/oreo-fox/nijiiro-egg) (`GPBT03` ARM926 — Tamagotchi ON / Meets / Some), [infinition/capybara](https://github.com/infinition/capybara) (`SONIX_CM3` Cortex-M3 — Tamagotchi Paradise & Paradise MyLab), and [chrispilot2293/Irdroid-USB](https://github.com/chrispilot2293/Irdroid-USB) (real USB IrDA hardware transceiver support). Built with a **Material 3 Expressive** interface (floating pill navigation, collapsible Play action FAB, tile-grid Library, and Android 17 foldable/tablet adaptive layouts), **155+ switchable vector device shells**, **Dual-Device Concurrent Emulation & Virtual Linking**, **Real Hardware USB IrDA Linking**, **Tamagotchi Pix Live Rear/Front Android Camera, Touch-Swipe & Shutter**, **Tamagotchi P's Virtual Deco Pierce (VDP)**, **4U/4U+ NFC, BUMP & Touch Card Support**, **In-App Auto-Updater**, **First-Run Setup Wizard with Smart ROM Pack Auto-Installer & Custom URL Changer**, **Portable Save Backup Export/Restore**, **real-time Home Screen Widgets** (including **Frameless SVG Controls** with live audio), an **integrated Wear OS companion app**, and a **live interactive WFF Watch Face**.

> **ℹ️ Notes for v3.6.5:**
> - **Tama-Go Gotchi Figure Fix**: Fixed the `R_PA_DATA` figure-detect pin mask in `T7ColorCore` (matching TamaCube `tamago_core.c`) and added binary `xx AA 55` header auto-detection so Gotchi Figures are reliably detected when attached regardless of filename.
> - **RTC Calendar Date Sync Fixes (`+C` through `4U` & `Paradise`)**: Updated `S1C33Periph` & `TamaColorEngine` to match TamaCube's unconditional calendar sync & 1 s / 10 s resync watchdog (catching cold-boot/Load date resets on `+C`, `iD`, `iD L`, `P's`, and `4U/4U+`), and fixed `CapybaraColorCore` to sync Paradise's true 12-byte `u16[6]` SRAM calendar struct live.
> - **Hardware USB IrDA (`iD` Outgoing, `ON/Meets` RX/TX, & MCS7780 38 kHz TX)**: Added TX-EOF optical air-time pacing for `iD` and `ON/Meets` (so emulated-initiated handshakes keep Slot-0 RX open for physical replies), defaulted `ON/Meets` to `9600 bps` with IrLAP `XID`/`SNRM`/`UA`/`DISC` negotiated baud tracking (removing the 380 ms chip-resetting auto-scanner), and re-enabled MCS7780 38 kHz TX for `+C` / Connection V3 / Uratama with an inline hardware note in Controls.
> - **Wear OS Classic Arc Display (`Tama-Go`, `Friends`, `Monster`) & Devilgotchi Color Fix**: Reclassified `Tama-Go` and `Friends` as non-color classic devices and `Tamagotchi Monster` as a classic/vintage arc-icon device on Wear OS (unwarped center gameplay LCD + arced top/bottom status icons on both Wear App and Watch Face), and fixed the Devilgotchi SVG `#reflector` fill (`#bfcbe2`) eliminating the pink tint on Wear OS.

<p align="center">
  <img src="docs/screenshots/tamagotchi-umino.png" width="215" alt="Tamagotchi Umino on Emugotchi Android" />
  <img src="docs/screenshots/tamagotchi-uratama.png" width="215" alt="Tamagotchi Uratama with custom LCD ink and floating controls" />
  <img src="docs/screenshots/tamagotchi-yasashii.png" width="215" alt="Tamagotchi Yasashii on Emugotchi Android" />
  <img src="docs/screenshots/wearos-clock-sync.png" width="215" alt="Device Clock Sync and Wear OS Watch Companion settings" />
</p>

## What's New in v3.6.5

- **Tama-Go Gotchi Figure Detection Fix**:
  - Fixed `T7ColorCore` `R_PA_DATA` pin masking (`keys.inv() and 0x0F`, setting `CD = 1` on bit 5 when attached and preserving button bits 0–3, matching `maragotchi/tamacube`) and reset SPI reader state on attach/detach.
  - Added TamaCube's binary `xx AA 55` header auto-detection to `GameRepository` so Gotchi Figure files are automatically recognized regardless of filename or folder.
- **RTC Calendar Date Sync Fixes (`+C` through `4U` & `Paradise`)**:
  - Fixed `+C`, `iD`, `iD L`, `P's`, and `4U/4U+` calendar date syncing by writing all 7 BCD RTC registers unconditionally (even during cold-boot/Load/clock-set) and running TamaCube's 1-second (first 60 s) / 10-second calendar resync watchdog in `TamaColorEngine`.
  - Rewrote `CapybaraColorCore` Paradise SRAM calendar sync to match Paradise's real 12-byte `u16[6]` (`year, month, day, hour, minute, second`) struct from `infinition/capybara` and wired `needsCalendarResync` so Paradise date & time sync live after boot/load.
- **Hardware USB IrDA Fixes (`iD` Initiating, `ON/Meets` RX & TX, MCS7780 38 kHz TX)**:
  - Added TX-EOF (`0xC1`) optical air-time pacing in `S1C33Periph` and `Gpbt03Sys` while keeping RX instant so emulated `iD` and `ON/Meets` keep their Slot-0 RX window open when initiating a link to a real device.
  - Defaulted `IR_MIX_MEETS` (`ON / Meets / M!x`) to `9600 bps`, removed the destructive 380 ms chip-resetting MCS7780 auto-scanner, and added IrDA 1.1 IrLAP frame-aware baud tracking (`XID` → `9600 bps`, `SNRM`/`UA` TLV negotiated speed switch, `DISC`/`DM` → `9600 bps`).
  - Re-enabled MCS7780 38 kHz TX strictly for `+C`, Connection V3, and Uratama (keeping SIR models protected) with a clear hardware note in Controls explaining that bidirectional 38 kHz RX requires an Irdroid USB / USB IR Toy.
- **Wear OS Classic Arc Display & Devilgotchi Color Fix**:
  - Removed the Color Tama classification from `Tama-Go` and `Tamagotchi Friends` (monochrome 4-shade LCDs) and treated `Tamagotchi Monster` like a classic/vintage device on Wear OS (`TAMAGOTCHI_CLASSIC` category, unwarped center screen + top/bottom icons arced around the round watch edges on both the Wear OS app and Watch Face).
  - Fixed the Devilgotchi SVG `#reflector` fill (`#fac1c4` → `#bfcbe2`) across all 4 Devilgotch shells so Wear OS arc-icon mode renders with the authentic neutral icy-blue display instead of a pink tint.

---

## Installation (APK)

### 1. Install on Android Phone or Tablet
1. Download the latest signed APK:
   - **[Emugotchi-Android-v3.6.5-signed.apk](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-Android-v3.6.5-signed.apk)** *(includes the embedded Wear OS companion app & Watch Face — installs cleanly over previous releases)*
   - Verification checksums: **[SHA256SUMS.txt](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/SHA256SUMS.txt)**
2. Open the downloaded `.apk` file on your Android device.
3. If prompted, allow **Install unknown apps** for your browser or file manager, then tap **Install**.
4. Open **Emugotchi** and follow the quick **First-Run Setup Wizard** to configure background running, notifications, color screen keep-awake, and ROM setup (including an optional custom ROM pack URL override). Future updates can be installed directly inside the app via **Controls → App Updates**.

### 2. Install the Wear OS Companion App & Watch Face on Your Watch
Because Emugotchi is distributed directly as an APK rather than through Google Play, the phone app includes a built-in **Direct Wireless ADB Installer**:
1. Open **Emugotchi** on your phone and go to the **Controls** tab → **Wear OS Watch Companion** *(at the top)*.
2. Tap **Direct Install to Watch (Wireless ADB)** and follow the 3-step on-screen wizard:
   - Connect your watch and phone to the same Wi-Fi network.
   - On your watch, unlock **Developer options** (*Settings → About watch → Software info → tap Build number 7 times*), then enable **ADB debugging** and **Wireless debugging**.
   - Tap **Pair new device** on your watch, enter (or auto-scan) the IP, Pairing Port, and 6-digit Pairing Code, then enter the main Wireless debugging Connection Port to push, install, and launch both the **Emugotchi** Wear OS app and **Emugotchi Live** Watch Face directly on your watch.
3. On first launch, the Wear OS companion runs a quick **Setup Wizard** (swipe tutorial, circular screen layout, and Live Mirror vs. Standalone mode) and automatically pushes your phone's ROMs to watch storage over `ChannelClient` in the background.

*(Prefer manual sideloading? You can also download the standalone **[Emugotchi-WearOS-v3.6.5-signed.apk](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WearOS-v3.6.5-signed.apk)** and **[Emugotchi-WatchFace-v3.6.5-signed.apk](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WatchFace-v3.6.5-signed.apk)** directly.)*

### 3. Add a Live Home Screen Widget
1. Long-press an empty space on your Android home screen and open **Widgets**.
2. Drag **Emugotchi Handheld** onto your home screen.
3. Pick any loaded/playable ROM from the selector, toggle **Frameless SVG Controls** (for direct SVG button taps with no frame) and **Live Widget Sound**, then tap **Place Live Device on Home Screen**.

---

## Loading External ROMs (Tamagotchi & Other Virtual Pets)

Several handhelds (such as Classic & Color Tamagotchi, Tamagotchi Monster, Digimon, Digimon Color / Pendulum Color, Zelda Game Watch, and Super Mario Bros. Game Watch) are distributed **without** copyrighted ROM dumps.

> **Tip:** The **First-Run Setup Wizard** (or **Controls → Download ROM Pack**) can automatically download, extract, and recursively scan/attach your ROMs and BIOSes — or you can enter a custom ROM pack URL at any time.

Once you have a ROM file (`.bin` / `.srom` / `.tnx`) or custom `.brick` package on your phone:
1. Open the **Library** tab in Emugotchi.
2. Tap any device tile to expand its editions, then tap **ROM** (or the **Change ROM** icon on any playable edition) to attach or swap its `.bin` file directly via Android's system file selector, **or** tap **Link Folder** to attach a whole directory at once.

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
  * Tamagotchi Yasashii / **Yasashii English Patched**, 1998 (Kotlin E0C6200)
  * **Devilgotchi**, 1998 (Kotlin TamaNest TNX9 / E0C6200)
  * **Tamagotchi Monster (Devilgotchi Color)** (External standalone `.bin` ROM cartridge runtime on Devil shells)
  * Tamagotchi Santaclautch, 1998 (Kotlin E0C6200 TNX128)
  * Tamagotchi TamaOtch, 1998 (Kotlin E0C6200)
  * Tamagotchi Connection V3 / Connection V3 (US), 2006 (Kotlin SPLB32 + Virtual & USB IrDA Link)
  * Tamagotchi Uratama, 2006 (Kotlin SPLB32 + Virtual & USB IrDA Link + `#2F857C` teal pixels)
  * **Tamagotchi Plus Color / Hexagontchi** (JP & EN), 2008–2009 (Kotlin S1C33 Color + Virtual & USB IrDA Link)
  * **Tamagotchi iD / Lovely Melody**, 2009–2010 (Kotlin S1C33 Color + Virtual & USB IrDA Link)
  * **TamaTown Tama-Go**, 2010 (Kotlin TamaCube T7 6502 4-Shade LCD + Vector Icons + Gotchi Figures + Virtual IR Link)
  * **Tamagotchi iD L / 15th Anniversary (JP & EN) / Princess Spacy**, 2011–2012 (Kotlin S1C33 Color + Virtual & USB IrDA Link)
  * **Tamagotchi P's**, 2012 (Kotlin S1C33 Color + VDP + Virtual & USB IrDA Link)
  * **Tamagotchi Friends**, 2013 (Kotlin TamaCube T7 6502 4-Shade LCD + Vector Icons & Backdrop + NFC/BUMP Link)
  * **Tamagotchi 4U / 4U+**, 2014–2015 (Kotlin S1C33 Color + Peer NFC, BUMP & `.jpeg`/`.bin` Touch Card)
  * **Tamagotchi M!x** (Dream V1/V2, Spacey, Melody, Sanrio, Gift, 20th Anniv.), 2016–2017 (Kotlin S1C33L27 Color + Virtual & USB IrDA Link)
  * Tamagotchi Mini 2017 (GPL191X)
  * **Tamagotchi ON / Meets / Some** (Magic, Fairy, Fantasy, Pastel, Sanrio, Sweets, Wonder Garden, **Some Fairy**, **Some Magic**), 2018–2020 (Kotlin GPBT03 ARM926 Color + Virtual & USB IrDA Link)
  * **Tamagotchi Pix** (Wave 2, Party), 2021–2022 (Kotlin TamaCube Sonix Cortex-M3 Color + **4th Top Shutter Button + Live Android Camera**)
  * **Tamagotchi Smart** (Japanese, English, NiziU Ver.), 2021 (Kotlin u'nSP 2.0 + GPL951 Touch Screen + Sound Link)
  * **Tamagotchi Paradise** (Land, Water, Sky, Jade Forest, Tropical, Glacier, Neon Planets) & **Tamagotchi Paradise MyLab**, 2025 (Kotlin Sonix Cortex-M3 Color + PR #25 Cache + Swipe Zoom Dial + Virtual SD + UART Link)
* **Digimon & Other Virtual Pets**
  * **Digimon Color** — V1–V5, Monster Hunter, Godzilla (JP & EN; Kotlin TamaNest GPCE4 / u'nSP 2.0 + ST7735)
  * **Digimon Pendulum Color** — V0–V9, Godzilla (Kotlin TamaNest GPCE4 / u'nSP 2.0 + ST7735 + Shake)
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
- Tamagotchi ON / Meets / Some (GPBT03 / ARM926) emulation architecture: [oreo-fox/nijiiro-egg](https://github.com/oreo-fox/nijiiro-egg).
- Tamagotchi Paradise & Paradise MyLab (Sonix SNC73410 Cortex-M3) emulation architecture: [infinition/capybara](https://github.com/infinition/capybara).
- Real hardware USB IrDA transceiver driver support: [chrispilot2293/Irdroid-USB](https://github.com/chrispilot2293/Irdroid-USB).
