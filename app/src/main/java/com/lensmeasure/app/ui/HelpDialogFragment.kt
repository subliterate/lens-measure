package com.lensmeasure.app.ui

import android.app.AlertDialog
import android.app.Dialog
import android.os.Bundle
import androidx.fragment.app.DialogFragment
import com.lensmeasure.app.BuildConfig
import com.lensmeasure.app.MainActivity
import com.lensmeasure.app.R

class HelpDialogFragment : DialogFragment() {

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val guide = """
            LensMeasure v${BuildConfig.VERSION_NAME}

            1. Auto AI (Instant Recognition & Auto-Measure)
            • Point at any object — recognizes everyday objects on-device AND fits straight edges (rectangles/quads) as well as smooth curves (circles, ovals, freeform silhouettes).
            • AR 3D Scale: Uses ARCore Depth + 3D Plane Projection to measure automatically with zero reference card.
            • Auto Ref Card: Place a credit card in view for millimeter-exact perspective-corrected sizing on any Android phone.
            • Distance Est.: Uses real camera focal length + distance slider when neither AR nor a card is used.
            • Tap any detected object to inspect full Perimeter, Area & Dimensions; tap SAVE to log & export.

            2. AR 3D Manual Tape Measure
            • Best for custom point-to-point rooms, furniture, walls & boxes (0.3 m – 6 m).
            • Line: Tap + to chain multiple segments, ✓ to finish.
            • Height: Tap + at the base on the floor, then aim straight up at the top edge.
            • Area: Tap + on 3+ corners to compute 3D planar Area & Perimeter.

            3. Photo Ruler (Reference Calibration + 1-Tap Auto Scan)
            • Works on EVERY Android phone; highest millimeter precision for flat/small objects.
            • Place a Credit Card, A4 sheet, or Coin beside the object, tap SNAP (or import from Gallery), then tap ✨ Auto to snap corners & detect objects automatically — or fine-tune with the 2.6× magnifying loupe.

            4. Tilt Height (Trigonometry)
            • Best for tall/distant objects (doors, walls, trees, buildings) from 2 m – 40 m away.
            • Set Camera Height slider → aim at base (Lock Base) → tilt up to top (Lock Top).
        """.trimIndent()

        return AlertDialog.Builder(requireContext())
            .setTitle(R.string.help_title)
            .setMessage(guide)
            .setPositiveButton("Got It", null)
            .setNeutralButton("Check for Updates") { _, _ ->
                (activity as? MainActivity)?.openUpdateDialog(preload = null)
            }
            .create()
    }
}
