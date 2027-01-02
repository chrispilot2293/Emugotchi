# Emugotchi — The All-in-One Tamagotchi & Digimon Emulator for Android & Wear OS

<p align="center">
  <a href="https://github.com/chrispilot2293/Emugotchi/releases/latest"><img src="https://img.shields.io/github/v/release/chrispilot2293/Emugotchi?label=Download%20Latest%20APK&style=for-the-badge&color=4CAF50" alt="Download latest Emugotchi Android APK from GitHub Releases" /></a>
  <img src="https://img.shields.io/badge/Android-8.0%2B-3DDC84?style=for-the-badge&logo=android&logoColor=white" alt="Android 8.0 and above supported" />
  <img src="https://img.shields.io/badge/Wear%20OS-Companion%20%26%20Watch%20Face-4285F4?style=for-the-badge&logo=wearos&logoColor=white" alt="Wear OS smartwatch companion app and live watch face" />
  <img src="https://img.shields.io/badge/100%25%20Pure%20Kotlin-ART%20Native-7F52FF?style=for-the-badge&logo=kotlin&logoColor=white" alt="100% Pure Kotlin ART Emulation Cores" />
</p>

**Emugotchi** is the most complete open-source **Tamagotchi emulator for Android and Wear OS** — unifying **every dumped Tamagotchi generation from 1996 to 2025** (Vintage P1/P2/Angel/Umino/Morino/Devilgotchi/Santaclautch, Connection V3/Uratama, Tama-Go, Friends, Plus Color, Hexagontchi, iD, iD L, P's, 4U/4U+, M!x, ON/Meets/Some, Pix with live Android camera, Smart touchscreen, and Tamagotchi Paradise + MyLab), **Digimon V-Pet / Digimon Color / Digimon Pendulum Color**, and **40+ classic 1980s–1990s LCD Brick Games** inside one **100% pure-Kotlin (ART)** Material 3 Expressive app.

> **Looking for the latest APK?** Grab the signed Android Phone/Tablet, Wear OS Companion, and Wear OS Watch Face APKs directly from the **[GitHub Releases page](https://github.com/chrispilot2293/Emugotchi/releases/latest)**.

---

## Screenshots

### Color, Vintage, Camera & Foldable Dual-Device Linking (Android Phone & Tablet)

<p align="center">
  <img src="docs/screenshots/dual-device-link-idl-ps.png" width="760" alt="Emugotchi Android foldable dual-device virtual link connecting Tamagotchi iD L 15th Anniversary and Tamagotchi P's side by side" />
</p>

<p align="center">
  <img src="docs/screenshots/tamagotchi-paradise.png" width="240" alt="Tamagotchi Paradise Neon Planets running on Emugotchi Android emulator with rotary zoom dial" />
  <img src="docs/screenshots/tamagotchi-pix-live-camera.png" width="240" alt="Tamagotchi Pix Party running on Emugotchi Android with live phone camera feed and top shutter button" />
  <img src="docs/screenshots/tamagotchi-mix-20th.png" width="240" alt="Tamagotchi Mix 20th Anniversary Color emulator on Android Material 3 UI" />
</p>

<p align="center">
  <img src="docs/screenshots/tamagotchi-uratama.png" width="240" alt="Tamagotchi Uratama Connection emulator on Android with custom teal LCD pixels and star antenna shell" />
  <img src="docs/screenshots/tamagotchi-p2.png" width="240" alt="Classic 1997 Tamagotchi P2 vintage emulator on Android with custom vector shell" />
  <img src="docs/screenshots/tamagotchi-umino.png" width="240" alt="Tamagotchi Umino Ocean English Patch running on Emugotchi Android emulator" />
</p>

### Wear OS Smartwatch Companion, Live Watch Face & Frameless Home Screen Widget

<p align="center">
  <img src="docs/screenshots/wearos-tamagotchi-paradise.png" width="205" alt="Tamagotchi Paradise running on Wear OS smartwatch with circular wrap display" />
  <img src="docs/screenshots/wearos-tamagotchi-color-arc.png" width="205" alt="Tamagotchi Color running on Wear OS smartwatch with arc-arranged circular icons" />
  <img src="docs/screenshots/wearos-tamagotchi-umino.png" width="205" alt="Tamagotchi Umino running on Wear OS smartwatch with vintage arc icons" />
  <img src="docs/screenshots/homescreen-widget-devilgotchi-monster.png" width="215" alt="Live interactive frameless Android home screen widget running Tamagotchi Monster Devilgotchi Color" />
</p>

---

## Why Emugotchi? Complete Feature Overview

Unlike single-generation emulators or desktop-only ports, **Emugotchi** brings every active open-source Tamagotchi & Digimon emulation engine together natively on Android and Wear OS:

| Capability | Details |
| :--- | :--- |
| **All Tamagotchi Generations (1996–2025)** | Vintage (`P1`, `P2`, `Angel`, `Umino`, `Morino`, `Mothra`, `Genjintch`, `Yasashii`, `Devilgotchi`, `Santaclautch`, `TamaOtch`, `Monster/Devilgotchi Color`), Connection (`V3`, `Uratama`, `Tama-Go` + Gotchi Figures, `Friends`), Color (`+Color`, `Hexagontchi`, `iD`, `iD L`, `P's` + VDP, `4U`/`4U+` + NFC/BUMP/Touch Cards, `M!x`, `ON`/`Meets`/`Some`, `Pix` + live camera, `Smart` touchscreen, `Paradise` + `MyLab`). |
| **Digimon & Classic Brick Games** | Full support for **Digimon Color** (V1–V5, Monster Hunter, Godzilla), **Digimon Pendulum Color** (V0–V9, Godzilla), **Digimon Ver. 1–4** (2-Pin Battle Link), **Digivice D-Power / D-Tector**, Pocket Pikachu, and 40+ 1980s–1990s LCD handhelds & Brick Games (`E-23 96-in-1`, `Keychain 55-in-1`, Zelda & Mario Game Watches). |
| **100% Pure-Kotlin (ART) Engine** | Zero Python/C/Rust runtime overhead—every CPU core (`E0C6200`, `SPLB32`, `S1C33`, `GPBT03 ARM926`, `Sonix Cortex-M3`, `T7 6502`, `GPL951 u'nSP 2.0`, `GPCE4`) runs natively in Kotlin/ART with smooth 60 FPS audio & save states. |
| **Dual-Device Virtual Linking** | Run **two emulated handhelds side-by-side** on the same phone, tablet, or foldable to visit, battle, jogress, trade, and marry via emulated IR (`iD`, `iD L`, `P's`, `M!x`, `ON`/`Meets`/`Some`, `V3`, `Uratama`, `Tama-Go`), NFC/BUMP (`4U`/`4U+`, `Friends`), UART (`Paradise` ↔ `MyLab`), Sound Link (`Smart`), and 2-Pin (`Digimon`). |
| **Real Hardware USB IrDA Support** | Connect emulated handhelds directly to **real physical Tamagotchis** using USB IrDA transceivers (`Irdroid-USB` / USB IR Toy, `MosChip MCS7780`, FTDI/CP210x/CH340 SIR adapters) with live IR diagnostic logging. |
| **Wear OS App & Live WFF Watch Face** | Dedicated **Wear OS companion app** with **Snapdragon Wear optimized standalone cores** and **full-resolution / high-bitrate Phone Mirror** (Bluetooth or Wi-Fi), featuring **Full Screen (Edge Fill)**, **Wrap**, **Convex Wrap**, **Concave Wrap**, **Cropped**, and **Arc Icon** circular watch layouts, swipe controls, Paradise crown/bezel zoom, Smart 4-quadrant touch, automatic Phone ↔ Watch version check, and a **live interactive WFF Watch Face** with AMOLED AOD. Includes a built-in **Wireless ADB Direct Installer** from the phone app. |
| **Live Home Screen Widgets** | Place live, interactive handhelds directly on your Android home screen—including a **Frameless SVG Controls** mode with live sound and per-widget ROM selection. |
| **175+ Switchable Vector Shells & Multi-Session** | Switch custom vector SVG shells on the fly, import your own `.svg` shells with Smart Auto-Button Mapping, switch back/forth with **ROM History**, customize per-device LCD pixel colors, run multiple concurrent sessions per model, sync hardware RTC date & time automatically, and export/restore portable save backups. |
| **Material 3 Expressive & Adaptive Layouts** | Modern Android 16/17 Material You dynamic color UI with floating pill navigation, per-device viewbox action FABs (main + linked device), expandable tile-grid Library, foldable/tablet split layouts, screen-off keep-awake service, attention-call push notifications, and built-in **GitHub Releases Auto-Updater**. |

---

## Installation & Download (Signed APKs)

### 1. Android Phone, Tablet, or Foldable
1. Download the latest signed release from **[GitHub Releases](https://github.com/chrispilot2293/Emugotchi/releases/latest)**:
   - **`Emugotchi-Android-v3.7.1-signed.apk`** *(includes the embedded Wear OS companion app & Watch Face — signed consistently with SHA-256 `911f239480e8b2d41a1d06c7a634c718a2d57fb399378be335b5e3799c0f6762` so upgrades install seamlessly over previous versions)*
   - **`SHA256SUMS.txt`** *(checksum verification file)*
2. Open the downloaded `.apk` on your Android device and allow **Install unknown apps** if prompted.
3. Launch **Emugotchi** and follow the **First-Run Setup Wizard** to configure background running, attention-call notifications, keep-awake color screens, and ROM setup. Future updates are detected automatically via **Controls → App Updates** directly from GitHub Releases.

### 2. Wear OS Smartwatch Companion & Live Watch Face
> **Important Update Notice (v3.7.1):** Updating the phone APK does **not** automatically overwrite the watch app on sideloaded installs. To receive the new **Wear OS stability improvements, Snapdragon Wear optimized standalone cores, full-resolution / high-bitrate mirroring, and Convex/Concave wrap modes**, please **manually update the Wear OS companion app** via **Controls → Wear OS Watch Companion → Direct Install to Watch (Wireless ADB)** (or **Share APK** / `adb install`). Emugotchi now automatically checks your paired watch's version on launch and prompts you whenever an update is needed.

Emugotchi includes a built-in **Direct Wireless ADB Installer** right inside the phone app:
1. Open **Emugotchi** on your phone → **Controls** tab → **Wear OS Watch Companion**.
2. Tap **Direct Install to Watch (Wireless ADB)** and follow the guided 3-step setup:
   - Connect your watch and phone to the same Wi-Fi network.
   - On your watch, enable **Developer options** (*Settings → About watch → Software info → tap Build number 7 times*), then turn on **ADB debugging** and **Wireless debugging**.
   - Tap **Pair new device** on your watch, enter (or auto-scan) the IP, Pairing Port, and 6-digit Pairing Code, then enter the Connection Port to push and install both the **Emugotchi** Wear OS app and **Emugotchi Live** Watch Face.
3. On first launch, the Wear OS companion runs an interactive **Setup Wizard** (swipe tutorial, circular screen layout, Live Mirror vs. Standalone mode) and automatically pushes your ROMs from phone to watch storage.

*(Prefer manual sideloading via `adb install`? Download **`Emugotchi-WearOS-v3.7.1-signed.apk`** and **`Emugotchi-WatchFace-v3.7.1-signed.apk`** directly from **[GitHub Releases](https://github.com/chrispilot2293/Emugotchi/releases/latest)**.)*

### 3. Live Home Screen Widgets
1. Long-press your Android home screen → **Widgets** → drag **Emugotchi Handheld** onto your screen.
2. Pick any playable ROM, enable **Frameless SVG Controls** and **Live Widget Sound** if desired, and tap **Place Live Device on Home Screen**.

---

## Acquiring & Attaching ROMs

Emugotchi does not bundle copyrighted ROM dumps in the APK. You can dump your own hardware cartridges or search preservation archives such as **archive.org** for Tamagotchi, Digimon, and vintage LCD handheld ROM dumps (for Digimon Color / Pendulum Color, you also need the 64 KB BIOS `internal_rom_221017A.bin`).

Once you have ROM files (`.bin` / `.srom` / `.tnx`) or custom `.brick` packages on your device:
1. Open the **Library** tab in Emugotchi.
2. Tap any handheld tile to expand its editions, then tap **ROM** to attach a file via Android's system file selector (or revert to a previous dump via **ROM History**), **or** tap **Link Folder** to auto-scan and attach an entire ROM folder at once.

---

## Full List of Supported Handhelds & Virtual Pets

### Tamagotchi (Chronological, 1996–2025)
- **Vintage Era (1996–1998):** Tamagotchi P1 (JP, EN, Card Match, Oyajitchi EN, Bill+Grave), Tamagotchi P2 (JP, EN, V1/V2 Slots), Mothra, Tamagotchi Angel (JP & EN), Genjintch (JP & EN), Morino (JP & EN), Umino / Ocean (JP & EN), Yasashii & Yasashii English Patched, **Devilgotchi** (`TNX9`), **Tamagotchi Monster (Devilgotchi Color)** (external standalone `.bin` cartridge runtime), **Santaclautch** (`TNX128`), TamaOtch (JP & EN).
- **Connection / Plus Era (2004–2013):** Tamagotchi Connection V3 (EU & US), Tamagotchi Uratama (`#2F857C` teal pixels), **TamaTown Tama-Go** (4-shade LCD + vector icons + **Gotchi Figures** + IR Link + Tap-to-Pet), **Tamagotchi Friends** (4-shade LCD + vector icons + NFC/BUMP Link + Tap-to-Pet).
- **Color Era (2008–2025):**
  - **Tamagotchi Plus Color / Hexagontchi** (JP & EN) — S1C33 Color + IR Link + Tap-to-Pet
  - **Tamagotchi iD / Lovely Melody** (JP & EN) — S1C33 Color + Virtual & USB IrDA Link
  - **Tamagotchi iD L / 15th Anniversary / Princess Spacy** (JP & EN) — S1C33 Color + Virtual & USB IrDA Link
  - **Tamagotchi P's** (JP & EN) — S1C33 Color + **Virtual Deco Pierce (VDP)** + **4-Way Link** + Virtual & USB IrDA Link
  - **Tamagotchi 4U / 4U+** (JP & EN) — S1C33 Color + **NFC, BUMP & `.jpeg`/`.bin` Touch Cards**
  - **Tamagotchi M!x** (Dream V1/V2, Spacey, Melody, Sanrio, Gift, 20th Anniversary) — S1C33L27 + IR Link (M!x ↔ M!x & M!x ↔ ON/Meets)
  - **Tamagotchi Mini (2017)** — GPL191X
  - **Tamagotchi ON / Meets / Some** (Magic, Fairy, Fantasy, Pastel, Sanrio, Sweets, Wonder Garden ON, Some Fairy & Magic) — GPBT03 ARM926 + IR Link + **MyMeets / Mixing Meets BLE** + Tap-to-Pet
  - **Tamagotchi Pix** (Wave 2, Pix Party) — Sonix Cortex-M3 + **4th Top Shutter Button + Live Rear/Front Android Camera + Touch Swipes**
  - **Tamagotchi Smart** (JP, EN, NiziU Ver.) — GPL951 u'nSP 2.0 + **4-Quadrant Capacitive Touch Screen** + **TamaSmaCard** + Sound Link
  - **Tamagotchi Paradise** (Land, Water, Sky, Jade Forest, Tropical, Glacier, Neon Planets) & **Paradise MyLab** — Sonix SNC73410 Cortex-M3 + Swipe Rotary Zoom Dial + Lab Long-Press + Virtual SD + Virtual & **Real Hardware USB-UART Link**

### Digimon & Other Digital Pets
- **Digimon Color:** V1–V5, Monster Hunter, Godzilla (JP & EN; GPCE4 / u'nSP 2.0 + 2-Pin Battle Link + Keep Display On + Official Vector Shells)
- **Digimon Pendulum Color:** V0–V9, Godzilla (GPCE4 / u'nSP 2.0 + Shake + 2-Pin Battle Link + Keep Display On + Official Vector Shells)
- **Classic Digimon & Digivices:** Digimon Ver. 1 (JA/JB/ES), Ver. 2J, Ver. 3J, Ver. 4J (2-Pin Battle Link), D-Power Digivice EU 1.01, D-Tector Digivice US 2.00
- **Other Vintage Digital Pets:** Pocket Pikachu, Nikko Virtual Pet, Mickey Deluxe, Apollo 2-in-1 / Prince & Princess / 8-in-1, Elfin Twins, Pocket Puppy, Big Cat 9-in-1, Super Gyaoppi 9-in-1, Hitorikko Chicken & Dinosaur, Mini Pets 8-in-1

### Classic 1980s–1990s Brick Games & LCD Handhelds
- Brick Game E-23 PLUS MARK II 96-in-1, E-88, E-S88, E-33, GA888, Stack Challenge, Keychain 55-in-1, GA-878, Micon KC-32, Apollo 126-in-1 / 18-in-1, McDonald's Chicken Nugget, Zelda Game Watch, Super Mario Bros. Game Watch, and 25+ classic LCD handhelds.

---

## Frequently Asked Questions (FAQ)

### How do I play Tamagotchi ON, Meets, Pix, Smart, or Paradise on Android?
Download the latest signed APK from **[GitHub Releases](https://github.com/chrispilot2293/Emugotchi/releases/latest)**, install it on Android 8.0+, and attach your ROM dump in the **Library** tab. Emugotchi runs all Color generations natively in Kotlin/ART with no external plugins or RetroArch setup needed.

### Can I play Tamagotchi on a Wear OS smartwatch (Pixel Watch, Galaxy Watch, OnePlus Watch)?
Yes! Emugotchi includes a full **Wear OS companion app** (with **Snapdragon Wear optimized standalone cores**) and a **live interactive Watch Face** with circular **Edge Fill**, **Wrap**, **Convex Wrap**, **Concave Wrap**, **Cropped**, and **Arc Icon** display modes, gesture swipe controls, Paradise crown/bezel zoom, and Smart touch support. You can run devices directly in **Standalone mode** on your watch or stream live in **full-resolution / high-bitrate Phone Mirror mode** (over Bluetooth or Wi-Fi/mobile data) with watch speaker audio.

### Can Emugotchi link two Tamagotchis together or connect to a real Tamagotchi?
Yes! Tap the **Link** button in the Play tab to run two compatible emulated handhelds simultaneously in **Dual-Screen Virtual Link** mode (supports IR, 4U/Friends NFC/BUMP, Paradise ↔ MyLab UART, Smart Sound Link, and Digimon 2-Pin battles), or connect nearby phones over **Wi-Fi LAN** (recommended) / **Bluetooth** (see known link status notes below). You can also plug in a supported **USB IrDA transceiver** (Irdroid-USB / USB IR Toy or MCS7780) or **USB-UART adapter** (for real Tamagotchi Paradise hardware) to connect with physical devices.

### Does Emugotchi support Tamagotchi P's Deco Pierces, 4U Touch Cards, TamaSmaCards, and Tama-Go Figures?
Yes — Emugotchi supports loading `.vdp`/`.png` Virtual Deco Pierces on **Tamagotchi P's**, `.bin`/`.jpeg` Touch Cards on **4U / 4U+**, **TamaSmaCards** on **Tamagotchi Smart**, **Gotchi Figures** (`.bin` with auto-detection) on **TamaTown Tama-Go**, and **TamaCube `.tmod` Mods**.

---

## Changelog

### What's New in v3.7.1 (Includes All Fixes & Changes Since v3.6.8)

#### Emulation Speed & Core Fixes
- **Tamagotchi Paradise & Paradise My Lab Speeds Fixed**: Optimized the Sonix Cortex-M3 core for Android/ARM64 (packed single-array 16K instruction cache, register-local cycle counters, accurate SNC73410 XIP Flash wait-state modeling, direct backing-array MMU fast paths, and calibrated frame pacing) so both Base Paradise and Paradise My Lab run at authentic 1.00× speed and pitch. Also updated the core with latest upstream `capybara` commits and fixed accelerated event/meter drain on Paradise.
- **Digimon Color & Pendulum Color Battle Link & Freeze Fixes**: Fixed immediate battle link failure on the 2nd device (Dual-Screen, Wi-Fi, and Bluetooth) by porting TamaNest's exact 2-pin falling-edge handshake, and eliminated frequent freezes by adding `blit_ok()` ROM-hash verification and fixing stuck wake-button debounce.
- **TamaCube Core & Feature Updates**: Updated **Pix**, **ON/Meets/Some**, **M!x**, and **Smart** cores and link protocols from TamaCube; fixed **M!x ↔ ON/Meets** and **P's ↔ P's** linking; added **P's 4-Way** linking (host + up to 3 partners), **TamaSmaCard** support, **TamaCube `.tmod` Mods**, **TamaCube Tap-to-Pet** (with interactive LCD touch-screen call & pet controls on `+Color`, `Hexagontchi`, `Tama-Go`, `Friends`, and `ON/Meets/Some`), **MyMeets / Mixing Meets BLE** advertising fixes (`TMGC_meets` / `0xFFF0`), and **real Paradise hardware USB-UART linking**.

#### Multiplayer & Linking Status Notes
- **Nearby Wi-Fi vs. Bluetooth**:
  - **Bluetooth connection currently fails** on **Connection V3**, **Uratama**, and **+Color**. Other models work over Bluetooth, though **Wi-Fi LAN connection is more reliable** across all supported models.
  - **4U / 4U+ Link Tip**: Open and initialize the connection menu on **one device only**, leaving the second device awake on its Home screen before tapping Bump.
  - **ON / Meets / Some**: Added automatic IR UART FIFO recovery on port close/reopen to prevent stuck links.
- **Online Play (Experimental / Still in Testing)**: Online play is still in active testing and is **not working for most models yet** — currently only partially working for some models (**Tama-Go** is the only model that has partially connected so far).

#### Wear OS Companion & Watch Face Upgrades
- **Wear OS Stability, Speed & Visual Upgrades**: Implemented dedicated **Snapdragon Wear optimized standalone cores** bundled inside the Wear OS APK, upgraded color mirroring to **full-resolution / high-bitrate JPEG + 16-bit 22.05 kHz PCM audio**, added **Convex Wrap** and **Concave Wrap** circular display modes, and added an automatic **Phone ↔ Watch version check** prompt on main app launch.
- **Manual Companion Update Required**: Go to **Controls → Wear OS Watch Companion** and manually update your watch via **Direct Install to Watch (Wireless ADB)** or **Share APK** so the new Wear OS stability and speed improvements take effect.

#### UI, Shells & Quality of Life
- **Digimon Color & Pendulum Color Shells + Keep Display On**: Added the full suite of official Digimon Color & Pendulum Color SVG shells and Keep Display On support.
- **Smart Custom SVG Auto-Mapper & Haptics Fix**: Added automatic button hitbox scanning for user-imported SVGs and fixed haptic feedback breaking when switching shells.
- **Play & Library Improvements**: Moved the main Play action FAB into the main device viewbox, added a **2nd collapsible FAB (link+menu icon)** inside the linked 2nd device viewbox, added **ROM History** to the Select ROM button for 1-tap reverting, and made new sessions started from the Link menu automatically save to the Library.

### Previous: v3.6.8
- **Wear OS Tamagotchi Monster Arc Icons Fix**: Separated top and bottom scratch `Bitmap` buffers in `CircularColorLcdRenderer` so Android's deferred hardware-accelerated `Canvas` never overwrites the top icon row when rendering the bottom row, and refined bevel/corner trimming so all active Monster icons stay sharp on `#FEC4C3` pink in both Standalone and Phone Mirror modes.
- **Paradise My Lab Emulation Speed Boost**: Initial `CortexM3Cpu` My Lab throughput improvements (`MYLAB_GRAIN_PERIPHERIQUES = 2048`, `65,536` WFI cap, and fast high-24-bit SD trap filtering).
- **Standard GitHub Releases Distribution & Auto-Updater**: Switched official APK publishing and `AppUpdateManager` auto-update checks to standard GitHub Releases (`releases/latest`) with SHA-256 verification.

---

## Credits & Upstream Projects

Emugotchi is proudly built upon the research, documentation, and open-source emulation architectures of the virtual-pet preservation community:

- Classic LCD CPU cores, peripherals, and base SVG format: [azya52/BrickEmuPy](https://github.com/azya52/BrickEmuPy)
- Color Series Tamagotchi (`S1C33`) emulation architecture: [maragotchi/tamaemu](https://github.com/maragotchi/tamaemu) (GPL-3.0)
- Tamagotchi Pix, Tama-Go, and Friends emulation architecture: [maragotchi/tamacube](https://github.com/maragotchi/tamacube)
- Tamagotchi M!x, 4U/4U+ NFC/BUMP/Touch Card, Devilgotchi, Digimon Color, and Digimon Pendulum Color: [WavieGotchi/TamaNest](https://github.com/WavieGotchi/TamaNest)
- Tamagotchi Smart (`u'nSP 2.0 / GPL951`) and ON/Meets IR architecture: [TryTheSauceBoss/tamagotchi-libretro](https://github.com/TryTheSauceBoss/tamagotchi-libretro) (GPL-3.0)
- Tamagotchi ON / Meets / Some (`GPBT03 / ARM926`) architecture: [oreo-fox/nijiiro-egg](https://github.com/oreo-fox/nijiiro-egg)
- Tamagotchi Paradise & Paradise MyLab (`Sonix SNC73410 Cortex-M3`) architecture: [infinition/capybara](https://github.com/infinition/capybara)
- USB IrDA hardware transceiver driver support: [chrispilot2293/Irdroid-USB](https://github.com/chrispilot2293/Irdroid-USB)
