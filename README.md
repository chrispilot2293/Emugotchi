# Emugotchi — Signed Release APKs

All APKs in this branch are signed with the same persistent release keystore (`com.brickemupy.android` / `com.brickemupy.watchface`, SHA-256 cert `911f239480e8b2d41a1d06c7a634c718a2d57fb399378be335b5e3799c0f6762`), so every update installs cleanly over previous versions without losing saves.

## Latest Release — v3.5.5 (`versionCode = 24`)

- **[Emugotchi-Android-v3.5.5-signed.apk](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-Android-v3.5.5-signed.apk)** — Main Android Phone/Tablet APK (includes embedded Wear OS Companion & Watch Face APKs for 1-click Wireless ADB Direct Install).
- **[Emugotchi-WearOS-v3.5.5-signed.apk](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WearOS-v3.5.5-signed.apk)** — Standalone Wear OS Companion APK (`armeabi-v7a` + `arm64-v8a`).
- **[Emugotchi-WatchFace-v3.5.5-signed.apk](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WatchFace-v3.5.5-signed.apk)** — Pure Watch Face Format (WFF v2, `hasCode="false"`) Watch Face APK (`Emugotchi Live`, for Google Pixel Watch & Wear OS 4–6).
- **[SHA256SUMS.txt](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/SHA256SUMS.txt)** — SHA-256 verification checksums.

### Highlights in v3.5.5

- **Material 3 Expressive Redesign & Android 17 Foldable/Tablet Support**:
  - Floating pill bottom navigation bar matching Google's Material 3 Expressive concept design, automatically switching to a floating vertical pill Navigation Rail on unfolded foldables, tablets, and desktop windows (`>= 600dp`).
  - "Your Mix"-inspired Library redesign: bold display header + circular quick-play FAB, unselected handhelds as circular SVG preview bubbles that dynamically spring-expand into organic expressive hero capsules revealing editions, shells, ROM controls, and `+ Start New Tama`.
- **Tamagotchi Pix 4th Shutter Button & Live Android Camera**:
  - Added `topCap` camera shutter button across all 6 Pix SVGs plus a dedicated Play-screen shutter pill (completes setup and takes photos).
  - Wired Android's native `Camera2` (`320×240 YUYV`) feed directly into Pix's emulated GC0308 camera sensor with graceful fallback to the built-in feed.
- **Real Hardware USB IrDA Support (`chrispilot2293/Irdroid-USB`)**:
  - Pure-Kotlin Android USB Host drivers for Irdroid-USB / DP USB IR Toy, MosChip MCS7780, USB-UIRT, and FTDI / CP210x / CH340 / PL2303 Serial IrDA adapters to link with real physical Tamagotchi toys.
- **Tamagotchi Paradise PR #25 Optimization + MyLab & Tamagotchi Some**:
  - Ported latest `infinition/capybara` Cortex-M3 16K instruction cache, tight `executerDAffilee()` batch loop, TE-signature caching, and virtual FAT32 SD card for **Tamagotchi Paradise** and **Tamagotchi Paradise MyLab**.
  - Added **Tamagotchi Some** (`Some Fairy (KR)` & `Some Magic (KR)`) under **Tamagotchi ON / Meets / Some**.
- **All v3.5.3 Bug Fixes**:
  - Fixed **Tama-Go & Tamagotchi Friends** button-press freeze (`R_CLKCTL = 0x07` STOP fix + IRQ vector fallback).
  - Fixed **4U / 4U+ device-to-device NFC** peer linking (PN512 RF carrier handshake, active-low `IRQ` pin on `0x300392` bit 4, 250 ms peer-frame window, fine lockstep slices).
  - Fixed **Tamagotchi Monster (Devilgotchi Color)** early button-press init bug during egg hatching and attention cutscenes.
- **155+ Vector Shells, Icon Fixes & ROM Scanner Updates**:
  - Imported 14 new vector shells, applied default Morino icons to added Morino shells, fixed **TamaOtch** icon illumination (`CLS_TAMA` IDs), fixed default **Yasashii** permanently-red buttons, renamed `Yasashii (EN)` to **Yasashii English Patched**, and fixed auto-attachment for **Hexagontchi (JP/EN)**, **Plus Color (EN)**, **iD L 15th (EN)**, **Devilgotchi (`.tnx`)**, **Some**, **MyLab**, **Digimon Color**, and **Digimon Pendulum Color (V0–V9)**.

---

## Previous Releases

- **v3.5.3**: [Android](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-Android-v3.5.3-signed.apk) · [Wear OS](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WearOS-v3.5.3-signed.apk) · [Watch Face](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WatchFace-v3.5.3-signed.apk)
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
