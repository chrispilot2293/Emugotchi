# Emugotchi Signed APK Releases

Pre-built, release-signed Android, Wear OS, and WFF Watch Face APKs for **Emugotchi** (`com.brickemupy.android` & `com.brickemupy.watchface`). All APKs are signed with the same release keystore so newer releases install cleanly right over previous versions without losing saves.

## Latest Release — v3.6.1 (`versionCode 27`)

- **[Emugotchi-Android-v3.6.1-signed.apk](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-Android-v3.6.1-signed.apk)** *(Phone & Tablet — 60 MB, includes embedded Wear OS Companion & Watch Face for Direct Wireless ADB install)*
- **[Emugotchi-WearOS-v3.6.1-signed.apk](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WearOS-v3.6.1-signed.apk)** *(Standalone Wear OS Companion App — 11 MB, 100% pure Kotlin)*
- **[Emugotchi-WatchFace-v3.6.1-signed.apk](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WatchFace-v3.6.1-signed.apk)** *(Live Interactive Wear OS WFF Watch Face — 18 KB)*
- **[SHA256SUMS.txt](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/SHA256SUMS.txt)** — SHA-256 verification checksums.

### Highlights in v3.6.1

- **Paradise MyLab Speed Boost**:
  - Dedicated MyLab Cortex-M3 fast-path (`myLabFastMode`, 512-instruction peripheral polling grain, fast `0x1000xxxx` SD-trap guard, and larger frame/chunk budgets) that speeds up MyLab without changing main Paradise speed.
- **Library Long-Press Save-State Menu**:
  - Long-press any device edition, custom session, or classic handheld card in the **Library** tab to **Back Up Saved State** (`.zip`), **Restore Saved State**, or **Clear Saved State** (with confirmation).
- **USB IrDA Incoming RX Fix & Signal Analyzer**:
  - Fixed incoming USB IrDA detection when a physical Tamagotchi initiates transmission first: initializes protocol baud rate & Connection 38 kHz pulse-width mode on ROM load, reassembles multi-packet IR Toy 64-byte USB transfers, strips FTDI 2-byte modem status headers, and avoids swallowing immediate toy replies after TX `'C'` ACKs.
  - Added an **IrDA Signal Analyzer** card in **Controls → USB IrDA Hardware Linking** showing the active protocol, live TX/RX logs, capture toggle, clear, and one-tap `.log` export/share.
- **4U / 4U+ NFC Connection & Freeze Fix**:
  - Fixed the PN512 `R_STATUS1` bit-4 `IRq` register bug (no longer OR'd with `rfField`, stopping infinite ISR freeze loops), synchronized peer NFC bump wakeups with FIFO delivery, and fixed peer `IRQ_RX` delivery timing.
- **Re-Enabled +Color ↔ iD L Linking**:
  - Restored bidirectional **Tamagotchi Plus Color ↔ Tamagotchi iD L** compatibility in both link menus.
- **Wear OS Snapdragon Optimization, Crown Zoom Fix & Categorized Library**:
  - Rebuilt the Wear OS Color/Capybara execution profile (`watchFastMode` 4× peripheral grain, 2× cycle scaling, elevated render thread priority) and upgraded Live Mirror Mode with an asynchronous conflating 128×128 JPEG encoder + Bluetooth backpressure on phone and an off-thread conflating JPEG decoder on watch.
  - Fixed **Paradise Crown / Bezel Zoom** in both Mirror and Standalone modes via Activity-level `dispatchGenericMotionEvent` and active mirrored Paradise tracking.
  - Organized the **Wear OS Library** into collapsible categories (**Tamagotchi Color**, **Tamagotchi Classic**, **Digimon**, **Brick Games & Other**) with cached SVG device shell thumbnails.

---

## Previous Releases

- **v3.6.0**: [Android](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-Android-v3.6.0-signed.apk) · [Wear OS](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WearOS-v3.6.0-signed.apk) · [Watch Face](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WatchFace-v3.6.0-signed.apk)
- **v3.5.6**: [Android](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-Android-v3.5.6-signed.apk) · [Wear OS](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WearOS-v3.5.6-signed.apk) · [Watch Face](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WatchFace-v3.5.6-signed.apk)
- **v3.5.5**: [Android](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-Android-v3.5.5-signed.apk) · [Wear OS](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WearOS-v3.5.5-signed.apk) · [Watch Face](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WatchFace-v3.5.5-signed.apk)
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
