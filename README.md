# Emugotchi — Signed Release APKs (`v3.6.8`)

Download the latest signed release APKs below (signed with the consistent Emugotchi release key, SHA-256 `911f239480e8b2d41a1d06c7a634c718a2d57fb399378be335b5e3799c0f6762`, so updates install cleanly over previous versions):

- **Android Phone / Tablet APK (includes embedded Wear OS companion & Watch Face):**
  [Emugotchi-Android-v3.6.8-signed.apk](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-Android-v3.6.8-signed.apk)
- **Standalone Wear OS Companion APK:**
  [Emugotchi-WearOS-v3.6.8-signed.apk](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WearOS-v3.6.8-signed.apk)
- **Standalone Wear OS WFF Watch Face APK:**
  [Emugotchi-WatchFace-v3.6.8-signed.apk](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WatchFace-v3.6.8-signed.apk)
- **SHA-256 Checksums:**
  [SHA256SUMS.txt](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/SHA256SUMS.txt)

## What's New in v3.6.8
- **Wear OS Tamagotchi Monster Arc Icons Fix**:
  - Separated top and bottom scratch `Bitmap` buffers in `CircularColorLcdRenderer` so Android's hardware-accelerated `Canvas` DisplayList never overwrites the top icon row when rendering the bottom row (restoring both Monster and Friends arc icons).
  - Refined Monster icon bevel/corner trimming (`7%` edge trim + `16%` corner triangle cut + `luma < 146` ink preservation) so active Monster icons render sharply on `#FEC4C3` pink in both Standalone and Phone Mirror modes.
- **Paradise My Lab Emulation Speed Fix**:
  - Resolved the CPU-bound throughput bottleneck in `CortexM3Cpu` for Paradise My Lab (`res + 2` Flash-XIP / `res shl 1` RAM cycle scaling, `MYLAB_GRAIN_PERIPHERIQUES = 2048`, `65,536` WFI cap, and high-24-bit SD card trap filtering) while keeping base Tamagotchi Paradise speed untouched.

## Recent Highlights (v3.6.6 – v3.6.7)
- **Wear OS `Full Screen (Edge Fill)` & Quartic `Wrap` Modes**, cropped/resized `+C..P's` arc icons, top banner removal on Color devices, classic device background toggle, and native **Tamagotchi Smart** 4-quadrant touch & swipe on Wear OS.
- **Tamagotchi Smart** edge-triggered touch hold + 6% midline hysteresis fix on phone, **USB IrDA** GPBT03 register diagnostics and manual MCS7780 baud/pulse overrides, and **Wear OS Library** `Connection Series` & `ON / Meets / Some` grouping fixes.
