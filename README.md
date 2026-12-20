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
/opt/gradle-8.5/bin/gradle testDebugUnitTest assembleDebug
```

The installable APK is generated at:
`app/build/outputs/apk/debug/app-debug.apk`

To install onto a connected Android phone via USB debugging:
```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```
