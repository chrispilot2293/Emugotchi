# Emugotchi — Signed Release APKs (`v3.6.6`)

Download the latest signed release APKs below (signed with the consistent Emugotchi release key, SHA-256 `911f239480e8b2d41a1d06c7a634c718a2d57fb399378be335b5e3799c0f6762`, so updates install cleanly over previous versions):

- **Android Phone / Tablet APK (includes embedded Wear OS companion & Watch Face):**
  [Emugotchi-Android-v3.6.6-signed.apk](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-Android-v3.6.6-signed.apk)
- **Standalone Wear OS Companion APK:**
  [Emugotchi-WearOS-v3.6.6-signed.apk](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WearOS-v3.6.6-signed.apk)
- **Standalone Wear OS WFF Watch Face APK:**
  [Emugotchi-WatchFace-v3.6.6-signed.apk](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WatchFace-v3.6.6-signed.apk)
- **SHA-256 Checksums:**
  [SHA256SUMS.txt](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/SHA256SUMS.txt)

## What's New in v3.6.6
- **Paradise My Lab +25% Speed Boost**: Increased `MYLAB_CYCLES_PER_FRAME` (`1,920,000` → `2,400,000`), `MYLAB_INSTRUCTIONS_PER_CHUNK` (`96,000` → `140,000`), and `MYLAB_GRAIN_PERIPHERIQUES` (`512` → `768`) with Flash-XIP wait-state pacing in `CortexM3Cpu` while leaving base Tamagotchi Paradise speed untouched.
- **Wear OS Circular Display, Edge-Only Wrap & Arc Icons**:
  - Restored Full Screen (Wrap) for newer Color models (`4U/4U+`, `M!x`, `ON/Meets/Some`, `Pix`, `Smart`, `Paradise`, `Digimon Color`) with an edge-only smoothstep mesh that keeps the inner 68%×68% completely flat and undistorted while curving only the outermost edge pixels to the circular screen radius.
  - Added dedicated `CLASSIC_ARC_COLOR_LEGACY` arc layout for `+C`, `Hexagontchi`, `iD`, `iD Melody`, `iD L`, and `P's` with exact 24 px strip cropping, tighter non-intruding icon sizing, and collision avoidance against the center gameplay LCD.
  - Matched Tamagotchi Monster's arc bezel to Monster's pink icon background (`#FEC4C3`).
  - Stripped the pastel scalloped-heart background from Tamagotchi Friends arc icons in both Standalone and Phone Mirror modes.
  - Added a Wear OS Quick Menu toggle (**Classic BG: Device Art / Solid LCD**) to optionally show authentic SVG LCD background artwork in Full-Screen / Arc Icons mode for Classic and Connection handhelds.
  - Split Tamagotchi Paradise long-press on Wear OS into **Top 35% = Watch Quick Menu** and **Center/Bottom = Tamagotchi Lab Dial Hold**.
- **Wear OS Library Grouping**: Fixed the `"tamago"` substring bug that placed Classic Tamagotchis under TamaTown Tama-Go, grouped all `ON / Meets / Some` editions cleanly together, and added a new **Connection Series** category for Uratama, Connection V3, Tama-Go, and Friends.
- **USB IrDA Diagnostics & Controls**: Added live GPBT03 UART/clock register diagnostic logging (`REG | ...`), Manual MCS7780 SIR Baud Override chips (`Auto / 9.6k / 19.2k / 38.4k / 57.6k / 115.2k`) and TX Pulse Width toggle (`1.6µs` vs `3/16 Std`) in the Controls tab IrDA Signal Analyzer, and fixed `+C` envelope TX burst batching.
