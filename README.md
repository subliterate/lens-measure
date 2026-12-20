# LensMeasure — Hybrid Android Camera Measurement App

**LensMeasure** is a native Kotlin Android app that measures real-world objects through your camera lens using three complementary measurement engines:

1. **AR 3D Tape Measure** *(Google ARCore + Depth API + OpenGL ES 2.0)*
   - **Line / Chain**: Pin multiple 3D anchors to measure distances and multi-segment chains.
   - **Height**: Anchor the base of an object on the floor/table and tilt straight up — projects the camera center ray onto the exact vertical axis above the base point even when no surface exists behind the top edge.
   - **Area & Perimeter**: Pin 3+ corners on any horizontal, vertical, or tilted plane to compute live surface area and perimeter.
   - Automatic fallback to Photo Ruler on devices without ARCore.

2. **Photo Ruler (Reference Calibration)** *(Works on EVERY Android phone)*
   - Uses a **4-point Projective Homography (DLT)** solver for rectangular references (Credit/ID Card, A4 Sheet, US Letter, Custom W×H) to mathematically cancel out camera perspective tilt!
   - Also supports 2-point scale calibration for coins (US Quarter, 1 Euro, NZ $1) or 1D rulers.
   - Includes **SNAP freeze-frame**, **Gallery photo import** (EXIF-aware), **Lock Reference**, and a **2.6× Magnifying Loupe** above your finger for pixel-exact corner placement.
   - Supports **Line/Chain**, **Rectangle (W × H & Area)**, and **Polygon Area**.

3. **Tilt Height & Distance** *(CameraX + Sensor Fusion Trigonometry)*
   - Works on every Android phone with an orientation/gravity sensor for tall or distant objects (doors, walls, trees, buildings).
   - Digital spirit-level roll indicator + live pitch angle readout.
   - Two-step workflow: aim at object base → **Lock Base** (computes ground distance), then aim at top → **Lock Top** (computes true height above or below eye level).

4. **Units, Annotated Snapshots & History**
   - Instant toggle between **Metric** (`mm / cm / m`, `cm² / m²`) and **Imperial** (`in / ft' in"`, `in² / ft²`).
   - Saves annotated PNG snapshots to `Pictures/LensMeasure` and logs every measurement to local history with one-tap copy & delete.

## Build & Install

```bash
cd /home/winfish92/lens-measure
./gradlew testDebugUnitTest assembleDebug
```

The installable APK is generated at:
`app/build/outputs/apk/debug/app-debug.apk`

To install onto a connected Android phone via USB debugging:
```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## GitHub Actions Auto-Build & Releases

The workflow at `.github/workflows/android-build-release.yml` automatically runs unit tests and builds an installable APK:

- **Every push / PR to `main`:** Runs all unit tests, builds the APK, and uploads it as a downloadable Actions artifact (`LensMeasure-APK-...`).
- **Push a version tag (`v*`):** Builds the APK and automatically publishes a **GitHub Release** with the `.apk` and `.sha256` checksum attached:
  ```bash
  git tag v1.0.0
  git push origin v1.0.0
  ```
- **One-click manual release:** Open the **Actions → Android Build & Release → Run workflow** tab in GitHub, keep **Publish as a GitHub Release** checked, and optionally enter a tag like `v1.0.0`.

