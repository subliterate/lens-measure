package com.lensmeasure.app.math

import org.junit.Assert.assertEquals
import org.junit.Test

class UnitFormatterTest {

    @Test
    fun formatLengthMetric_switchesUnitsCleanly() {
        assertEquals("85.6 mm", UnitFormatter.formatLengthMeters(0.0856, UnitSystem.METRIC))
        assertEquals("42.5 cm", UnitFormatter.formatLengthMeters(0.425, UnitSystem.METRIC))
        assertEquals("2.15 m", UnitFormatter.formatLengthMeters(2.15, UnitSystem.METRIC))
    }

    @Test
    fun formatLengthImperial_switchesInchesToFeetInches() {
        assertEquals("3.37 in", UnitFormatter.formatLengthMillimeters(85.6, UnitSystem.IMPERIAL))
        assertEquals("6' 0.0\"", UnitFormatter.formatLengthMeters(1.8288, UnitSystem.IMPERIAL))
    }

    @Test
    fun formatArea_formatsMetricAndImperial() {
        assertEquals("46.2 cm²", UnitFormatter.formatAreaSqMillimeters(4620.0, UnitSystem.METRIC))
        assertEquals("2.50 m²", UnitFormatter.formatAreaSqMeters(2.5, UnitSystem.METRIC))
        assertEquals("10.76 ft²", UnitFormatter.formatAreaSqMeters(1.0, UnitSystem.IMPERIAL))
    }
}
