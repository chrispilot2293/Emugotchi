# Emugotchi — Signed Release APKs (`v3.6.5`)

Download the latest signed release APKs below (signed with the consistent Emugotchi release key, SHA-256 `911f239480e8b2d41a1d06c7a634c718a2d57fb399378be335b5e3799c0f6762`, so updates install cleanly over previous versions):

- **Android Phone / Tablet APK (includes embedded Wear OS companion & Watch Face):**
  [Emugotchi-Android-v3.6.5-signed.apk](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-Android-v3.6.5-signed.apk)
- **Standalone Wear OS Companion APK:**
  [Emugotchi-WearOS-v3.6.5-signed.apk](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WearOS-v3.6.5-signed.apk)
- **Standalone Wear OS WFF Watch Face APK:**
  [Emugotchi-WatchFace-v3.6.5-signed.apk](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WatchFace-v3.6.5-signed.apk)
- **SHA-256 Checksums:**
  [SHA256SUMS.txt](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/SHA256SUMS.txt)

## What's New in v3.6.5
- **Tama-Go Gotchi Figures**: Fixed `T7ColorCore` `R_PA_DATA` figure-detect pin logic (matching `maragotchi/tamacube`) and added binary `xx AA 55` header auto-detection in `GameRepository`.
- **RTC Calendar Date Sync (`+C` through `4U` & `Paradise`)**: Fixed S1C33 unconditional calendar sync + TamaCube 1 s / 10 s resync watchdog in `TamaColorEngine`, and fixed `CapybaraColorCore` to sync Paradise's real 12-byte `u16[6]` SRAM calendar struct live.
- **Hardware USB IrDA (`iD` Initiating, `ON/Meets` RX/TX, MCS7780 38 kHz TX)**: Added TX-EOF optical air-time pacing for `iD` and `ON/Meets`, defaulted `ON/Meets` to `9600 bps` with IrLAP `XID`/`SNRM`/`UA`/`DISC` negotiated baud tracking (removing the 380 ms chip-resetting auto-scanner), and re-enabled MCS7780 38 kHz TX strictly for `+C` / Connection V3 / Uratama with an inline hardware note in Controls.
- **Wear OS Classic Arc Display & Devilgotchi Tint Fix**: Reclassified `Tama-Go`, `Friends`, and `Tamagotchi Monster` as classic/vintage arc-icon devices on Wear OS (unwarped center screen + top/bottom arced icons on both Wear App and Watch Face), and fixed Devilgotchi's `#reflector` fill (`#bfcbe2`) eliminating the pink tint.
