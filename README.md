# Emugotchi Signed APK Releases

Pre-built, release-signed Android, Wear OS, and WFF Watch Face APKs for **Emugotchi** (`com.brickemupy.android` & `com.brickemupy.watchface`). All APKs are signed with the same release keystore so newer releases install cleanly right over previous versions without losing saves.

## Latest Release — v3.5.6 (`versionCode 25`)

- **[Emugotchi-Android-v3.5.6-signed.apk](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-Android-v3.5.6-signed.apk)** *(Phone & Tablet — includes embedded Wear OS Companion & Watch Face for Direct Wireless ADB install)*
- **[Emugotchi-WearOS-v3.5.6-signed.apk](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WearOS-v3.5.6-signed.apk)** *(Standalone Wear OS Companion App)*
- **[Emugotchi-WatchFace-v3.5.6-signed.apk](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WatchFace-v3.5.6-signed.apk)** *(Live Interactive Wear OS WFF Watch Face)*
- **[SHA256SUMS.txt](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/SHA256SUMS.txt)** — SHA-256 verification checksums.

### Highlights in v3.5.6

- **Tamagotchi Pix Enhancements**:
  - Added a **Rear / Front Camera** switcher pill next to Live Cam on devices with multiple cameras.
  - Added continuous **Left ↔ Right Swipe** across the three Pix touch buttons for clock screen access & petting.
  - Added **Long-Press** on the top shutter button / Play-screen Shutter pill to reliably open the Pix Camera app.
- **Core, Shell & Wear OS Fixes**:
  - **Tamagotchi Paradise Speed & Audio**: Enforced exact 96 MHz cycle budgets across TE-wait skips in `CapybaraColorCore` and added de-click envelope ramping in `CapybaraAudio` to fix fast emulation speed and audio clipping.
  - **Tamagotchi Paradise MyLab**: Fixed `TamagotchiParadiseMyLab.brick` (`SONIX_CM3`) and `"paradise-mylab"` core routing, fixing MyLab boot and adding bidirectional **Paradise ↔ MyLab** linking.
  - **Morino Shells**: Fixed malformed closing `</g>` XML in `MorinoBrown.svg` and `MorinoWhite.svg` (validated all 155+ SVGs via XML parser unit test).
  - **Wear OS Tamagotchi Monster**: Registered `MONSTER_ROM`, `GPCE4_DMC`, and `GPCE4_PENC` as color cores in `WearSyncedStore` so Monster loads in standalone mode and displays properly on the watch app.
  - **Link Matrix Cleanup**: Removed incompatible `+Color ↔ iD L` link entries from both menus (`+C` links only with `+C`, `Hexagontchi`, and `iD`).
- **UI Refinements & In-App Auto-Update**:
  - Reverted Library back to the clean expandable tile-grid layout while keeping the **Material 3 Expressive floating pill nav bar** (and vertical pill rail on foldables/tablets).
  - Replaced the bottom Play action bar with a **collapsible vertical-expanding FAB** (collapsed by default) so it never overlaps the pill nav bar, and automatically hides overlay controls when exiting Full-Screen LCD mode.
  - Reorganized the **Controls** tab: moved **Wear OS Watch Companion** to the top and collapsed **Touch & Overlay Input** and **Buttons & Keymap** by default.
  - Added **In-App Auto-Update** (silently checks on every app launch + manual **Check for Updates** button with SHA-256 verified APK download & install).

---

## Previous Releases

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
