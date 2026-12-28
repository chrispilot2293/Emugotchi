# Emugotchi (BrickEmuPy) Android & Wear OS Signed APKs (v3.5.3)

Signed with the same `brickemupy` release key (`com.brickemupy.android` / `com.brickemupy.watchface`) as all previous BrickEmuPy & Emugotchi releases so **Emugotchi v3.5.3** upgrades cleanly in-place without losing ROMs, saves, or settings.

> **⚠️ Known Issues in v3.5.3 (Color Tamagotchi Series):**
> <strike> - **Tamagotchi Color series emulation is bugged in this release**, and **all Color Tamagotchi models currently run slow**. Performance and color-series bugs will be fixed in the next update.</strike>
> </br>Apparently this issue was limited to the app-debug.apk and app-release is working fine.
> </br></br>- **Tamagotchi Pix** emulation is **now booting** (Wave 2 & Pix Party, rebased on TamaCube), though completing setup requires adding support for the top button.
> </br></br>- **Tamagotchi Paradise** emulation is **fixed** (v3.5.2 regression resolved), still needs speed improvements.
> </br></br>- **Tamagotchi 4U / 4U+** NFC: Still in development and Touch Spot working in this build, device connection is not.
-</br></br> - **Tamagotchi Monster** button controls aren't working (Devilgotchi b/w is fine).
-</br></br> **Tama-Go** and **Tamagotchi Friends** freeze when pressing buttons, emulation speed and sound fixed.

## Latest Release — v3.5.3 (`versionCode = 23`)

- **[Emugotchi-Android-v3.5.3-signed.apk](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-Android-v3.5.3-signed.apk)** — Main Android Phone/Tablet APK (includes embedded Wear OS Companion & Watch Face APKs for 1-click Wireless ADB Direct Install).
- **[Emugotchi-WearOS-v3.5.3-signed.apk](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WearOS-v3.5.3-signed.apk)** — Standalone Wear OS Companion APK (`armeabi-v7a` + `arm64-v8a`).
- **[Emugotchi-WatchFace-v3.5.3-signed.apk](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WatchFace-v3.5.3-signed.apk)** — Pure Watch Face Format (WFF v2, `hasCode="false"`) Watch Face APK (`Emugotchi Live`, for Google Pixel Watch & Wear OS 4–6).
- **[SHA256SUMS.txt](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/SHA256SUMS.txt)** — SHA-256 verification checksums.

### Highlights in v3.5.3

- **New Device Support**:
  - **Devilgotchi** (ported from `WavieGotchi/TamaNest`, attached to Devil shells under `Devilgotchi`).
  - **Tamagotchi Monster (Devilgotchi Color)** via external single `.bin` ROM loader under the `Devilgotchi` dropdown (skips title screen, renders clean screen + status icons on Devil shells with mapped controls). **Controls not working**
  - **Digimon Color** (V1–V5, Monster Hunter, Godzilla — JP & EN) & **Digimon Pendulum Color** (V1–V7, Godzilla) ported from `WavieGotchi/TamaNest` to Kotlin, with automatic `internal_rom_221017A.bin` BIOS attachment and unified Digimon SVG tile layout.
  - **Tamagotchi Yasashii (EN)** added to the Library and smart ROM scanner.
- **Core Rebases, Fixes & Connectivity**:
  - **Pix, Tama-Go & Friends Rebased on TamaCube** (`maragotchi/tamacube` Kotlin port): **Tamagotchi Pix is now booting** (Wave 2 & Party; Wave 1 removed from the Library).
  - **Fixed Tamagotchi Paradise Boot Regression** from v3.5.2 *(optimization coming in the future update)*.
  - **4U / 4U+ NFC, BUMP & Touch Card Support** ported from `WavieGotchi/TamaNest` with in-app 4U NFC controls.
  - **Plus Color ↔ iD Cross-Device IR Clock Normalization** (`20.0 MHz` vs `18.432 MHz`) onto a shared microsecond timeline. **Does not fix Plus Color ↔ iD connection.**
- **ROM Downloader, Library & Shell Fixes**:
  - Updated default ROM pack delivery with custom ROM Pack URL changer (First-Run Setup Wizard & fallback settings) and smart recursive archive scanner for all Tamagotchi/Digimon ROMs & BIOSes.
  - Imported 53 new SVG shells (140+ total), removed all placeholder SVGs, verified Tamagotchi Smart button/touch mappings, and fixed Umino new-shell icons, TamaOtch icons beyond Status, and missing top-middle/top-right button visuals on all Yasashii shells.

---

## Previous Releases

- **v3.5.2**: [Android](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-Android-v3.5.2-signed.apk) · [Wear OS](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WearOS-v3.5.2-signed.apk) · [Watch Face](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WatchFace-v3.5.2-signed.apk)
- **v3.5.1**: [Android](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-Android-v3.5.1-signed.apk) · [Wear OS](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WearOS-v3.5.1-signed.apk) · [Watch Face](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WatchFace-v3.5.1-signed.apk)
- **v3.5.0**: [Android](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-Android-v3.5.0-signed.apk) · [Wear OS](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WearOS-v3.5.0-signed.apk) · [Watch Face](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WatchFace-v3.5.0-signed.apk)
- **v3.1.0**: [Android](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-Android-v3.1.0-signed.apk) · [Wear OS](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WearOS-v3.1.0-signed.apk) · [Watch Face](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WatchFace-v3.1.0-signed.apk)
- **v3.0.0**: [Android](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-Android-v3.0.0-signed.apk) · [Wear OS](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WearOS-v3.0.0-signed.apk) · [Watch Face](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WatchFace-v3.0.0-signed.apk)
- **v2.1.1**: [Android](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-Android-v2.1.1-signed.apk) · [Wear OS](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WearOS-v2.1.1-signed.apk) · [Watch Face](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WatchFace-v2.1.1-signed.apk)
- **v2.1.0**: [Android](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-Android-v2.1.0-signed.apk) · [Wear OS](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WearOS-v2.1.0-signed.apk) · [Watch Face](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WatchFace-v2.1.0-signed.apk)
- **v2.0.1**: [Android](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-Android-v2.0.1-signed.apk) · [Wear OS](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WearOS-v2.0.1-signed.apk) · [Watch Face](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WatchFace-v2.0.1-signed.apk)
- **v1.8.0**: [Android](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/BrickEmuPy-Android-v1.8.0-signed.apk) · [Wear OS](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/BrickEmuPy-WearOS-v1.8.0-signed.apk) · [Watch Face](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/BrickEmuPy-WatchFace-v1.8.0-signed.apk)
- **v1.7.2**: [Android](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/BrickEmuPy-Android-v1.7.2-signed.apk) · [Wear OS](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/BrickEmuPy-WearOS-v1.7.2-signed.apk) · [Watch Face](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/BrickEmuPy-WatchFace-v1.7.2-signed.apk)
- **v1.7.1**: [Android](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/BrickEmuPy-Android-v1.7.1-signed.apk) · [Wear OS](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/BrickEmuPy-WearOS-v1.7.1-signed.apk) · [Watch Face](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/BrickEmuPy-WatchFace-v1.7.1-signed.apk)
- **v1.7.0**: [Android](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/BrickEmuPy-Android-v1.7.0-signed.apk) · [Wear OS](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/BrickEmuPy-WearOS-v1.7.0-signed.apk) · [Watch Face](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/BrickEmuPy-WatchFace-v1.7.0-signed.apk)
- **v1.6.0**: [Android](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/BrickEmuPy-Android-v1.6.0-signed.apk) · [Wear OS](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/BrickEmuPy-WearOS-v1.6.0-signed.apk) · [Watch Face](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/BrickEmuPy-WatchFace-v1.6.0-signed.apk)
- **v1.5.1**: [Android](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/BrickEmuPy-Android-v1.5.1-signed.apk) · [Wear OS](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/BrickEmuPy-WearOS-v1.5.1-signed.apk) · [Watch Face](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/BrickEmuPy-WatchFace-v1.5.1-signed.apk)
