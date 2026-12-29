# Emugotchi Signed APK Releases

Pre-built, release-signed Android, Wear OS, and WFF Watch Face APKs for **Emugotchi** (`com.brickemupy.android` & `com.brickemupy.watchface`). All APKs are signed with the same release keystore so newer releases install cleanly right over previous versions without losing saves.

## Latest Release — v3.6.0 (`versionCode 26`)

- **[Emugotchi-Android-v3.6.0-signed.apk](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-Android-v3.6.0-signed.apk)** *(Phone & Tablet — 60 MB, includes embedded Wear OS Companion & Watch Face for Direct Wireless ADB install)*
- **[Emugotchi-WearOS-v3.6.0-signed.apk](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WearOS-v3.6.0-signed.apk)** *(Standalone Wear OS Companion App — 11 MB, 100% pure Kotlin)*
- **[Emugotchi-WatchFace-v3.6.0-signed.apk](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WatchFace-v3.6.0-signed.apk)** *(Live Interactive Wear OS WFF Watch Face — 18 KB)*
- **[SHA256SUMS.txt](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/SHA256SUMS.txt)** — SHA-256 verification checksums.

### Highlights in v3.6.0

- **100% Pure Kotlin (ART) — Zero Python, C, or Rust Remnants**:
  - Ported all 15 remaining classic handheld CPU & sound cores (`T7741`, `T6770S`, `MSM50XX`, `LC5732`, `D750X`, `SPL02`/`SPL03`, `SPLB20`, `SPL81408`, `EM73000`, `GPL191X`/`SPL61X`, `STK55C324`, `M37520`, `KS56CX2X`, `KS57C2504`, `KS57C21308`) to pure Kotlin.
  - Completely removed Chaquopy (`libpython*.so`) and all remaining Python, Qt, C, and Rust files from the repository — cutting the Wear OS APK from ~36 MB to **11 MB** and Android APK from ~110 MB to **60 MB**.
- **USB IrDA Hardware Linking Fixed**:
  - Overhauled `UsbIrdaManager` to match `chrispilot2293/Irdroid-USB`: exclusive USB I/O arbitration (RX loop never steals IR Toy `0x3E` handshakes), firmware `rev > 224` TX/RX mode switching (`'n'`/`'m'`), UART & IR-envelope burst coalescing with tail-flush timers, MCS7780 length-prefixed framing, M!x IR TX bridging, live re-binding on USB attach, and a **Test IR Pulse** button.
- **Paradise MyLab Speed & Santaclautch Audio Fixes**:
  - Enabled the fast Cortex-M3 16K instruction-cache batch loop and parameterized GPIO pin 12 (`0x1C`) TE-wait skipping for **Paradise MyLab** without changing main Paradise speed.
  - Fixed Epson `E0C6200` `0xF75` buzzer/envelope gating so **Santaclautch** button beeps and attention-call chimes play cleanly instead of being silenced by `ENVON=0` / `R43=1`.
- **Wear OS Standalone Color Performance & Paradise Rotary Controls**:
  - Optimized standalone Wear OS Color & Paradise emulation (low-power watch emulation profile, 30 FPS dirty-checked rendering, zero-recomposition `WearColorLcdView`, background watch-face caching).
  - Added **Tamagotchi Paradise Watch Controls**: Google Crown (up = zoom in, down = zoom out), Samsung Bezel (left = zoom in, right = zoom out) with auto-detection + manual toggle, and screen long-press = Dial Button Long Press (Tamagotchi Lab) in both Standalone and Mirror modes.
- **Color Attention-Call Detection & Swipeable Play FAB**:
  - Ported Color Tamagotchi attention-call detection from `maragotchi/tamaemu` & `tamacube` to both Android and Wear OS.
  - Lifted the Play tab collapsible action FAB cleanly above the floating pill navigation bar and made it **swipeable to either the Left or Right edge** with a smooth spring animation.

---

## Previous Releases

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
