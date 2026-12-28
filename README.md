# Emugotchi (An ALL-IN-1 Tamagotchi & Digimon Emulator for Android & Wear OS + Various BrickEmuPy supported brick games)

**Emugotchi supports ALL generations of currently dumped Tamagotchi (Vintage/Connection), Tamagotchi Color, Digimon, and Digimon Color/Pendulum Color devices.**

**Emugotchi** is a native Android and Wear OS handheld LCD & virtual pet emulator powered by **100% pure-Kotlin (ART)** emulation cores ported from [azya52/BrickEmuPy](https://github.com/azya52/BrickEmuPy), [maragotchi/tamaemu](https://github.com/maragotchi/tamaemu) (`S1C33`), [maragotchi/tamacube](https://github.com/maragotchi/tamacube) (`Pix`, `Tama-Go`, `Friends`), [WavieGotchi/TamaNest](https://github.com/WavieGotchi/TamaNest) (`M!x`, `4U/4U+ NFC/BUMP/Touch Card`, `Devilgotchi`, `Digimon Color`, `Digimon Pendulum Color`), [TryTheSauceBoss/tamagotchi-libretro](https://github.com/TryTheSauceBoss/tamagotchi-libretro) (`Smart` u'nSP 2.0, `ON/Meets` IR), [oreo-fox/nijiiro-egg](https://github.com/oreo-fox/nijiiro-egg) (`GPBT03` ARM926 — Tamagotchi ON / Meets / Some), [infinition/capybara](https://github.com/infinition/capybara) (`SONIX_CM3` Cortex-M3 — Tamagotchi Paradise & Paradise MyLab), and [chrispilot2293/Irdroid-USB](https://github.com/chrispilot2293/Irdroid-USB) (real USB IrDA hardware transceiver support). Built with a redesigned **Material 3 Expressive** interface (floating pill navigation, "Your Mix"-inspired circular-to-capsule Library, and Android 17 foldable/tablet adaptive layouts), **155+ switchable vector device shells**, **Dual-Device Concurrent Emulation & Virtual Linking**, **Real Hardware USB IrDA Linking**, **Tamagotchi Pix Live Android Camera & Shutter**, **Tamagotchi P's Virtual Deco Pierce (VDP)**, **4U/4U+ NFC, BUMP & Touch Card Support**, **First-Run Setup Wizard with Smart ROM Pack Auto-Installer & Custom URL Changer**, **Portable Save Backup Export/Restore**, **real-time Home Screen Widgets** (including **Frameless SVG Controls** with live audio), an **integrated Wear OS companion app**, and a **live interactive WFF Watch Face**.

> **ℹ️ Notes for v3.5.5:**
> - All major v3.5.3 issues have been resolved in this release (Tamagotchi Pix top shutter button + live camera, Tamagotchi Paradise performance + MyLab, 4U / 4U+ device-to-device NFC linking, Tamagotchi Monster early-button init bug, and Tama-Go / Tamagotchi Friends button-press freeze).
> - Plus Color ↔ iD / iD L cross-device IR linking continues to be refined alongside hardware USB IrDA testing.

<p align="center">
  <img src="docs/screenshots/tamagotchi-umino.png" width="215" alt="Tamagotchi Umino on Emugotchi Android" />
  <img src="docs/screenshots/tamagotchi-uratama.png" width="215" alt="Tamagotchi Uratama with custom LCD ink and floating controls" />
  <img src="docs/screenshots/tamagotchi-yasashii.png" width="215" alt="Tamagotchi Yasashii on Emugotchi Android" />
  <img src="docs/screenshots/wearos-clock-sync.png" width="215" alt="Device Clock Sync and Wear OS Watch Companion settings" />
</p>

## What's New in v3.5.5

- **Material 3 Expressive UI Redesign & Android 17 Foldable/Tablet Layouts**:
  - **Floating Pill Navigation Bar**: Replaced the standard bottom bar with Google's Material 3 Expressive floating pill capsule, automatically adapting to a floating vertical pill Navigation Rail on unfolded foldables, tablets, and desktop windows (`>= 600dp`).
  - **"Your Mix"-Inspired Library**: Unselected handhelds appear as compact circular SVG preview bubbles alongside a bold expressive hero header and circular quick-play FAB; tapping any circle dynamically spring-expands it into an organic expressive hero capsule revealing editions, SVG shells, ROM controls, and `+ Start New Tama`.
- **Tamagotchi Pix 4th Shutter Button & Live Android Camera**:
  - Wired the top shell **Camera Shutter (`topCap`)** button across all 6 Pix SVGs plus a dedicated Play-screen shutter pill (allowing setup completion and taking photos).
  - Connected Android's native `Camera2` feed (`320×240 YUYV`) directly into Pix's emulated GC0308 camera sensor with graceful fallback to the built-in color feed when camera permission is disabled.
- **Real Hardware USB IrDA Support (`chrispilot2293/Irdroid-USB`)**:
  - Added pure-Kotlin Android USB Host drivers for **Irdroid-USB / Dangerous Prototypes USB IR Toy**, **MosChip MCS7780 Fast IrDA**, **USB-UIRT**, and **FTDI / CP210x / CH340 / PL2303 Serial IrDA** adapters so Emugotchi can connect directly with physical Tamagotchi toys (Connection V3, Uratama, Plus Color / Hexagontchi, iD, iD L, P's, M!x, ON / Meets / Some).
- **Tamagotchi Paradise Optimization + MyLab Support & Tamagotchi Some**:
  - Ported the latest `infinition/capybara` Cortex-M3 16K direct-mapped instruction cache (`PR #25`), tight `executerDAffilee()` batch loop, TE-signature caching, and virtual FAT32 SD card to significantly speed up **Tamagotchi Paradise** and add **Tamagotchi Paradise MyLab** support.
  - Added **Tamagotchi Some** (`Some Fairy (KR)` & `Some Magic (KR)`) under the **Tamagotchi ON / Meets / Some** Library section.
- **All v3.5.3 Bug Fixes**:
  - **Tama-Go & Tamagotchi Friends**: Fixed button-press freeze caused by STOP suppression on `R_CLKCTL = 0x07` and hardened interrupt vector dispatch.
  - **4U / 4U+ Device-to-Device NFC**: Fixed PN512 peer RF carrier handshake (`0xFE` carrier notify, active-low `IRQ` pin on `0x300392` bit 4, 250 ms peer-frame window, fine dual-link lockstep slices, and `IRQ_IDLE` completion).
  - **Tamagotchi Monster (Devilgotchi Color)**: Fixed early button-press initialization bug during egg hatching and non-interactive attention cutscenes (works for both existing and newly built `TamagotchiMonster.bin` ROMs).
- **155+ Vector Shells, Icon Fixes & ROM Pack Auto-Attachment**:
  - Imported 14 new vector shells (Meets Fairy/Magic/Fantasy/Pastel/Sanrio/Sweets, Some Fairy/Magic, Paradise MyLab White, and more).
  - Applied the default Morino icon set to `MorinoBrown.svg` and `MorinoWhite.svg`, fixed **TamaOtch** icon illumination (`CLS_TAMA` VRAM IDs across all 8 icons), fixed the default **Yasashii** shell's buttons staying permanently red, and renamed `Yasashii (EN)` to **Yasashii English Patched**.
  - Audited and updated the smart ROM pack scanner so **Hexagontchi (JP/EN)**, **Plus Color (EN)**, **iD L 15th (EN)**, **Devilgotchi (`.tnx`)**, **Some**, **Paradise MyLab**, **Digimon Color**, and **Digimon Pendulum Color (V0–V9)** attach cleanly on first scan.

---

## Installation (APK)

### 1. Install on Android Phone or Tablet
1. Download the latest signed APK:
   - **[Emugotchi-Android-v3.5.5-signed.apk](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-Android-v3.5.5-signed.apk)** *(includes the embedded Wear OS companion app & Watch Face — installs cleanly over previous releases)*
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

*(Prefer manual sideloading? You can also download the standalone **[Emugotchi-WearOS-v3.5.5-signed.apk](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WearOS-v3.5.5-signed.apk)** and **[Emugotchi-WatchFace-v3.5.5-signed.apk](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WatchFace-v3.5.5-signed.apk)** directly.)*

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
2. Tap any device circle to expand its editions, then tap **ROM** (or the **Change ROM** icon on any playable edition) to attach or swap its `.bin` file directly via Android's system file selector, **or** tap the folder button next to search to **Link Folder** for a whole directory at once.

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
  * **TamaTown Tama-Go**, 2010 (Kotlin TamaCube T7 6502 4-Shade LCD)
  * **Tamagotchi iD L / 15th Anniversary (JP & EN) / Princess Spacy**, 2011–2012 (Kotlin S1C33 Color + Virtual & USB IrDA Link)
  * **Tamagotchi P's**, 2012 (Kotlin S1C33 Color + VDP + Virtual & USB IrDA Link)
  * **Tamagotchi Friends**, 2013 (Kotlin TamaCube T7 6502 4-Shade LCD + NFC/BUMP Link)
  * **Tamagotchi 4U / 4U+**, 2014–2015 (Kotlin S1C33 Color + Peer NFC, BUMP & Touch Card)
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
