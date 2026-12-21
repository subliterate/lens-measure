# LensMeasure — Hybrid AI & AR Android Camera Measurement App

**LensMeasure** is a native Kotlin Android app that performs **instant on-device object recognition and automatic measurements** (for both straight-edged objects and smooth curved/circular/oval silhouettes), alongside manual precision tools:

1. **Auto AI — Instant Object Recognition & Automatic Measurement** *(On-device ML Kit + Pure-Kotlin CV Curve/Shape Fitter + ARCore / Homography / Pinhole Scale)*
   - Recognizes everyday objects on-device using **ML Kit Object Detection & Image Labeling** (offline, real-time).
   - Fits tight geometric models to **both straight edges AND smooth curves**:
     - **Straight-edged objects** (`Rectangle / Quad`): Ramer-Douglas-Peucker 4-corner detection + Rotating Calipers Minimum-Area Oriented Bounding Box (`W × H`, Area, Perimeter).
     - **Circular objects** (`Circle`): Kåsa algebraic least-squares circle fit (`Ø Diameter`, Circumference, Area).
     - **Elliptical / Oval objects** (`Ellipse`): Second-moment/PCA oriented ellipse fit (`Major × Minor Axes`, Ramanujan Perimeter, Area).
     - **Smooth continuous freeform curves** (`Curved Object`): Chaikin corner-cutting smooth contour tracing (eliminates pixel-staircase bias) with arc-length Perimeter, Shoelace Area, and OBB dimensions.
   - **3 Automatic Real-World Scale Engines**:
     - **AR 3D Depth & Plane Projection** (default on ARCore devices): Projects 2D straight/curved contours directly onto 3D AR planes (automatically un-warping oblique perspective!) or uses ARCore Depth API + camera intrinsics.
     - **Auto Ref Card** (works on every Android phone): Automatically detects an ISO Credit Card in view, computes a 4-corner perspective homography, and measures every other object on that plane in millimeters.
     - **Optical Pinhole Distance Est.**: Uses real Camera2 focal length & sensor size + working distance slider.
   - Includes temporal EMA tracking (`MeasurementTracker`) for jitter-free live readouts, tap-to-inspect, freeze/pause, and annotated PNG export.

2. **AR 3D Tape Measure** *(Google ARCore + Depth API + OpenGL ES 2.0)*
   - **Line / Chain**: Pin multiple 3D anchors to measure distances and multi-segment chains.
   - **Height**: Anchor the base of an object on the floor/table and tilt straight up — projects the camera center ray onto the exact vertical axis above the base point even when no surface exists behind the top edge.
   - **Area & Perimeter**: Pin 3+ corners on any horizontal, vertical, or tilted plane to compute live surface area and perimeter.

3. **Photo Ruler (Reference Calibration + 1-Tap `✨ Auto` Scan)** *(Works on EVERY Android phone)*
   - Uses a **4-point Projective Homography (DLT)** solver for rectangular references (Credit/ID Card, A4 Sheet, US Letter, Custom W×H) to mathematically cancel out camera perspective tilt.
   - **1-Tap `✨ Auto`**: Automatically finds and snaps the 4 amber corners onto the reference card AND detects/measures straight or curved target objects in the photo.
   - Includes **SNAP freeze-frame**, **Gallery photo import** (EXIF-aware), **Lock Reference**, and a **2.6× Magnifying Loupe** above your finger for pixel-exact corner placement.

4. **Tilt Height & Distance** *(CameraX + Sensor Fusion Trigonometry)*
   - Works on every Android phone with an orientation/gravity sensor for tall or distant objects (doors, walls, trees, buildings).
   - Digital spirit-level roll indicator + live pitch angle readout.
   - Two-step workflow: aim at object base → **Lock Base** (computes ground distance), then aim at top → **Lock Top** (computes true height above or below eye level).

5. **Units, Annotated Snapshots & History**
   - Instant toggle between **Metric** (`mm / cm / m`, `cm² / m²`) and **Imperial** (`in / ft' in"`, `in² / ft²`).
   - Saves annotated PNG snapshots to `Pictures/LensMeasure` and logs every measurement to local history with one-tap copy & delete.

6. **In-App Self-Updates (via GitHub Releases)**
   - Automatically checks `github.com/subliterate/lens-measure/releases/latest` on startup (rate-limited to once every 6 hours) and displays a non-intrusive update banner + badge dot when a newer semantic version is available.
   - Tap **`↓`** in the top bar (or **Check for Updates** in the `?` Guide) anytime to inspect release notes, stream-download the APK with live progress, **verify the `.sha256` cryptographic checksum**, and launch the Android installer via a scoped `FileProvider` (with seamless Android 8+ "Install unknown apps" permission handoff).
   - **Signing tip for permanent in-place updates:** The workflow caches its CI debug keystore automatically; for guaranteed signing continuity indefinitely, add four optional GitHub Repository Secrets (`RELEASE_KEYSTORE_BASE64`, `RELEASE_KEYSTORE_PASSWORD`, `RELEASE_KEY_ALIAS`, `RELEASE_KEY_PASSWORD`) so CI builds permanently signed release APKs.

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

