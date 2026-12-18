package io.esphome.app.service

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

/** Regression: Device Controls crashed the app (uncaught IllegalArgumentException in a coroutine) on odd device data. */
class RangeValuesTest {
    @Test
    fun saneValuesPassThrough() {
        assertEquals(RangeValues(10f, 30f, 21.5f, 0.5f), RangeValues.of(10f, 30f, 21.5f, 0.5f))
    }

    @Test
    fun valueIsBroughtIntoRange() {
        assertEquals(30f, RangeValues.of(10f, 30f, 99f, 1f).value)
        assertEquals(10f, RangeValues.of(10f, 30f, Float.NaN, 1f).value)
    }

    @Test
    fun brokenLimitsAndStepAreReplaced() {
        assertEquals(RangeValues(0f, 1f, 0f, 1f), RangeValues.of(Float.NaN, Float.NaN, Float.NaN, 0f))
        assertEquals(RangeValues(5f, 6f, 5f, 1f), RangeValues.of(5f, 5f, 5f, -2f))
        assertEquals(RangeValues(0f, 1f, 1f, 1f), RangeValues.of(0f, Float.POSITIVE_INFINITY, 7f, Float.NaN))
    }

    /** A number in percent has the unit "%", which is a conversion character in the template's format string. */
    @Test
    fun percentUnitIsEscaped() {
        assertEquals("50.0 %", String.format(Locale.ROOT, RangeValues.format("%"), 50f))
        assertEquals("21.5 °C", String.format(Locale.ROOT, RangeValues.format("°C"), 21.5f))
        assertEquals("3.0", String.format(Locale.ROOT, RangeValues.format(""), 3f))
    }
}
