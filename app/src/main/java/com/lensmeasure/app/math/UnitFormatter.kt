package com.lensmeasure.app.math

import java.util.Locale

enum class UnitSystem {
    METRIC,
    IMPERIAL
}

object UnitFormatter {

    private const val METERS_TO_INCHES = 39.37007874
    private const val SQ_METERS_TO_SQ_FEET = 10.76391042
    private const val SQ_METERS_TO_SQ_INCHES = 1550.0031

    fun formatLengthMeters(meters: Double, unitSystem: UnitSystem): String {
        val m = meters.coerceAtLeast(0.0)
        return when (unitSystem) {
            UnitSystem.METRIC -> when {
                m < 0.1 -> String.format(Locale.US, "%.1f mm", m * 1000.0)
                m < 1.0 -> String.format(Locale.US, "%.1f cm", m * 100.0)
                else -> String.format(Locale.US, "%.2f m", m)
            }
            UnitSystem.IMPERIAL -> {
                val totalInches = m * METERS_TO_INCHES
                if (totalInches < 12.0) {
                    String.format(Locale.US, "%.2f in", totalInches)
                } else {
                    val roundedTenths = Math.round(totalInches * 10.0)
                    val feet = (roundedTenths / 120L).toInt()
                    val remInches = (roundedTenths % 120L) / 10.0
                    String.format(Locale.US, "%d' %.1f\"", feet, remInches)
                }
            }
        }
    }

    fun formatLengthMillimeters(mm: Double, unitSystem: UnitSystem): String {
        return formatLengthMeters(mm / 1000.0, unitSystem)
    }

    fun formatAreaSqMeters(sqMeters: Double, unitSystem: UnitSystem): String {
        val a = sqMeters.coerceAtLeast(0.0)
        return when (unitSystem) {
            UnitSystem.METRIC -> when {
                a < 0.0005 -> String.format(Locale.US, "%.1f mm²", a * 1_000_000.0)
                a < 0.5 -> String.format(Locale.US, "%.1f cm²", a * 10_000.0)
                else -> String.format(Locale.US, "%.2f m²", a)
            }
            UnitSystem.IMPERIAL -> {
                val sqIn = a * SQ_METERS_TO_SQ_INCHES
                if (sqIn < 144.0) {
                    String.format(Locale.US, "%.2f in²", sqIn)
                } else {
                    String.format(Locale.US, "%.2f ft²", a * SQ_METERS_TO_SQ_FEET)
                }
            }
        }
    }

    fun formatAreaSqMillimeters(sqMm: Double, unitSystem: UnitSystem): String {
        return formatAreaSqMeters(sqMm / 1_000_000.0, unitSystem)
    }
}
