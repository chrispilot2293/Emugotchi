# Emugotchi — Signed Release APKs (`v3.6.7`)

Download the latest signed release APKs below (signed with the consistent Emugotchi release key, SHA-256 `911f239480e8b2d41a1d06c7a634c718a2d57fb399378be335b5e3799c0f6762`, so updates install cleanly over previous versions):

- **Android Phone / Tablet APK (includes embedded Wear OS companion & Watch Face):**
  [Emugotchi-Android-v3.6.7-signed.apk](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-Android-v3.6.7-signed.apk)
- **Standalone Wear OS Companion APK:**
  [Emugotchi-WearOS-v3.6.7-signed.apk](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WearOS-v3.6.7-signed.apk)
- **Standalone Wear OS WFF Watch Face APK:**
  [Emugotchi-WatchFace-v3.6.7-signed.apk](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WatchFace-v3.6.7-signed.apk)
- **SHA-256 Checksums:**
  [SHA256SUMS.txt](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/SHA256SUMS.txt)

## What's New in v3.6.7
- **Wear OS New `Full Screen (Edge Fill)` Mode + Crease-Free `Wrap` Mode**:
  - Added **Full Screen (Edge Fill)** mode alongside Cropped, Wrap, and Fit: displays the entire game screen 100% crisp, uncropped, and unwarped in the center while seamlessly extending the live edge pixels out to the circular watch rim via a GPU `CLAMP` shader.
  - Replaced the `Wrap` mesh with a crease-free quartic (`m^4`) edge-pull formula so the central 70%×70% stays straight (< 2% deviation) with zero horizontal/vertical barrel distortion while smoothly pulling outer edges to the circle.
- **Wear OS Monster, Older Color (`+C..P's`), Banner & Smart Touch**:
  - Fixed Tamagotchi Monster arc icons: stripped the 3D bevel frames and black corner triangles so crisp black Monster icons sit cleanly on exact `#FEC4C3` pink (no more muddy brown bezel or floating boxes).
  - Fixed Older Color (`+C..P's`) arc cropping (`27/28..100/101`) to remove the leftover icon border bleed on the center screen and resized icons up to a comfortable medium size (`0.215 * radius`).
  - Removed the top model-name banner on all newer Color devices for an unobstructed full-circle display.
  - Added native **Tamagotchi Smart 4-quadrant capacitive touch & swipe** on Wear OS (both Standalone and Phone Mirror) with **Long Press = Physical Home Button** and **Hold Top Edge / Two-Finger Tap = Quick Menu**.
- **Main App — Paradise My Lab Speed & Tamagotchi Smart Touch**:
  - Boosted Paradise My Lab speed by another ~12.5% (`MYLAB_CYCLES_PER_FRAME` `2,400,000` → `2,700,000`, `MYLAB_GRAIN_PERIPHERIQUES` `768` → `1024`) while leaving base Paradise unchanged.
  - Fixed Tamagotchi Smart over-sensitive multi-taps and broken swipes by replacing the sticky 12-frame post-release hold in `SmartColorCore` with an edge-triggered 5-frame minimum pulse + 1-frame swipe handoff, plus 6% midline quadrant hysteresis in `BrickHandheldView`.
