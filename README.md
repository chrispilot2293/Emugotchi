# Emugotchi (BrickEmuPy) Android & Wear OS Signed APKs (v3.5.1)

Signed with the same `brickemupy` release key (`com.brickemupy.android` / `com.brickemupy.watchface`) as all previous BrickEmuPy & Emugotchi releases so **Emugotchi v3.5.1** upgrades cleanly in-place without losing ROMs, saves, or settings.

## Latest Release — v3.5.1 (`versionCode = 21`)

- **[Emugotchi-Android-v3.5.1-signed.apk](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-Android-v3.5.1-signed.apk)** — Main Android Phone/Tablet APK (includes embedded Wear OS Companion & Watch Face APKs for 1-click Wireless ADB Direct Install).
- **[Emugotchi-WearOS-v3.5.1-signed.apk](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WearOS-v3.5.1-signed.apk)** — Standalone Wear OS Companion APK (`armeabi-v7a` + `arm64-v8a`).
- **[Emugotchi-WatchFace-v3.5.1-signed.apk](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WatchFace-v3.5.1-signed.apk)** — Pure Watch Face Format (WFF v2, `hasCode="false"`) Watch Face APK (`Emugotchi Live`, for Google Pixel Watch & Wear OS 4–6).
- **[SHA256SUMS.txt](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/SHA256SUMS.txt)** — SHA-256 verification checksums.

### Highlights in v3.5.1

- **Fixed Virtual Linking & Exact Hardware Compatibility Matrix**:
  - Fixed **Plus Color ↔ iD / iD L** GPIO-IR linking (dual-mode GPIO-IR on `iD` / `iD Melody` / `iD L` with dedicated `irgQ` FIFO + 32-slice lockstep interleaving).
  - Fixed **4U / 4U+ NFC** peer linking (unique per-instance PRNG seeds, disabled local Touch Spot hijack when linked, retained queued peer frames until `rxWait`, fixed `4u-plain` protocol mapping).
  - Enforced strict hardware link compatibility: removed incompatible **V3 ↔ Uratama**, restricted **+Color** to **+C / iD / iD L**, restricted **4U / 4U+** to **4U / 4U+**, and restricted **P's** to **P's / iD L**.
- **Fixed M!x Screen Freeze**: Removed erroneous RAM zeroing on awake babies so M!x refreshes smoothly after the egg and after hatching.
- **Performance & Audio Overhaul**:
  - **Tama-Go & Friends (`T7 6502`)**: Replaced boxed Kotlin bus lambdas with zero-boxing `T7Bus`, removed per-access modulo, and replaced broken zero-inserting audio resampler with smooth linear interpolation + boosted volume.
  - **Tamagotchi Smart (`u'nSP 2.0 + GPL951`)**: Instant ROM load (removed 16.7M-iteration allocation), zero-boxing bus, cropped PPU viewport rendering, 4× boosted SPU audio, and clamped frame catch-up bursts.
  - **Tamagotchi Paradise (`SONIX_CM3`)**: Added direct `WFI` fast-forward and higher frame chunk ceilings for smooth full-speed play, plus **long-press on the SVG zoom dial** to activate the **Tamagotchi Lab** menu.
- **New Santaclautch, TamaOtch & Updated Archive.org ROM Pack (`tamaroms-update/tamaroms.zip`)**:
  - Added **Santaclautch Tamagotchi** (`E0C6200` with TamaNest `TNX128` 128 KiB banking + clock sync, using the default White/Black P1 shell) and **Tamagotchi TamaOtch** (with shake sensor & clock sync).
  - Added library entries and auto-matching for English-patched vintage JP exclusives (**Angel, Umino, Morino, Mothra, Genjintch, TamaOtch, Santaclautch**), **P1** (Card Match JP/EN/Grave, Oyajitchi EN Patch, Bill & JP Grave Restored), and **P2 V1/V2** (Slots JP/EN, EN Patches).
  - Updated **ON / Meets** editions to clearly distinguish official English **Magic ON (EN)**, **Fairy ON (EN)**, and **Wonder Garden ON (EN)** from **Meets (EN Patch)** and **Meets (JP)**.
- **Animated SVG Tile Grid Library**: Redesigned the Tamagotchi library into SVG preview tiles that smoothly stretch-expand with spring animation to reveal all editions and concurrent sessions each represented by its exact SVG shell, and collapsed **Digimon** by default.

---

## Previous Releases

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
