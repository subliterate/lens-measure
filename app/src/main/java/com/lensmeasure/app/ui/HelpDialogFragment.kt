package com.lensmeasure.app.ui

import android.app.AlertDialog
import android.app.Dialog
import android.os.Bundle
import androidx.fragment.app.DialogFragment
import com.lensmeasure.app.R

class HelpDialogFragment : DialogFragment() {

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val guide = """
            1. AR 3D Tape Measure
            • Best for rooms, furniture, walls, boxes (0.3 m – 6 m).
            • Move your phone slowly in a figure-8 first until the status says "Surface Locked ✓".
            • Line: Tap + to chain multiple segments, ✓ to finish a chain.
            • Height: Tap + at the base on the floor, then aim straight up at the top edge.
            • Area: Tap + on 3+ corners of a floor/table/wall to compute Area & Perimeter.

            2. Photo Ruler (Reference Calibration)
            • Works on EVERY Android phone; highest precision for small objects (mm accuracy).
            • Place a Credit Card, A4 sheet, or Coin flat right next to the object on the same surface.
            • Tap SNAP to freeze the frame (or import from Gallery), then align the amber corners using the magnifying loupe.
            • Tap 🔒 Ref to lock calibration, then drag cyan handles to measure Line, Rect, or Area.
            • 4-corner references (Card / A4) automatically correct perspective tilt!

            3. Tilt Height (Trigonometry)
            • Best for tall or distant objects (trees, doors, buildings) from 2 m – 40 m away.
            • Stand on level ground with the object and set your Camera Height slider.
            • Step 1: Aim at where the object touches the ground → Lock Base.
            • Step 2: Tilt up to the top of the object → Lock Top.
        """.trimIndent()

        return AlertDialog.Builder(requireContext())
            .setTitle(R.string.help_title)
            .setMessage(guide)
            .setPositiveButton("Got It", null)
            .create()
    }
}
