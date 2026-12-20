package com.lensmeasure.app.data

/**
 * Standard physical reference objects for calibrating the Photo Ruler mode.
 * Rectangular presets use 4-corner perspective homography; circular/1D presets use 2-point scale.
 */
data class ReferencePreset(
    val id: String,
    val name: String,
    val widthMm: Double,
    val heightMm: Double?, // null => 2-point diameter / 1D bar; non-null => 4-corner perspective rectangle
    val description: String
) {
    val isRectangular: Boolean get() = heightMm != null && heightMm > 0.0

    companion object {
        val DEFAULTS = listOf(
            ReferencePreset(
                id = "credit_card",
                name = "Credit / ID Card",
                widthMm = 85.60,
                heightMm = 53.98,
                description = "ISO/IEC 7810 ID-1 (85.6 × 54.0 mm)"
            ),
            ReferencePreset(
                id = "a4_paper",
                name = "A4 Sheet",
                widthMm = 210.0,
                heightMm = 297.0,
                description = "ISO 216 A4 (210 × 297 mm)"
            ),
            ReferencePreset(
                id = "us_letter",
                name = "US Letter",
                widthMm = 215.9,
                heightMm = 279.4,
                description = "8.5 × 11 in (215.9 × 279.4 mm)"
            ),
            ReferencePreset(
                id = "us_quarter",
                name = "US Quarter Coin",
                widthMm = 24.26,
                heightMm = null,
                description = "Diameter 24.26 mm"
            ),
            ReferencePreset(
                id = "euro_1",
                name = "1 Euro Coin",
                widthMm = 23.25,
                heightMm = null,
                description = "Diameter 23.25 mm"
            ),
            ReferencePreset(
                id = "nz_1",
                name = "NZ $1 Coin",
                widthMm = 23.00,
                heightMm = null,
                description = "Diameter 23.00 mm"
            ),
            ReferencePreset(
                id = "ruler_10cm",
                name = "10 cm Ruler Segment",
                widthMm = 100.0,
                heightMm = null,
                description = "1D 100.0 mm reference line"
            )
        )
    }
}
