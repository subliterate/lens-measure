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

            1. Auto AI (Tap-to-Focus & Instant Measure)
            • Tap directly on ANY object on screen (or aim the center ring and tap SCAN) — focuses cleanly on that single object without background clutter!
            • Fits both straight edges (rectangles/quads) and smooth curves (circles, ovals, freeform silhouettes) and names the object on-device.
            • In AR 3D mode, the outline pins in 3D space at 60 FPS as you move the phone.
            • Use Fit (− / +) to instantly tighten or widen the outline on multi-colored or patterned objects.
            • Scale modes: AR 3D Depth/Planes (zero card), Auto Ref Card (place a credit card for mm precision), or Distance Est. (optical lens).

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
