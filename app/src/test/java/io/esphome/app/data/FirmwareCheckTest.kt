package io.esphome.app.data

import org.junit.Assert.assertEquals
import org.junit.Test

class FirmwareCheckTest {
    private fun image(name: String) = byteArrayOf(1, 2, 3) + name.encodeToByteArray() + 0 + byteArrayOf(9, 9)
    private val known = listOf("esphome-closet", "esphome-suitcase", "esphome-suitcase-2")

    @Test
    fun `own name matches`() = assertEquals(FirmwareCheck.Verdict.Match, FirmwareCheck.check(image("esphome-closet"), "esphome-closet", known))

    @Test
    fun `another device's firmware is named`() =
        assertEquals(FirmwareCheck.Verdict.Other("esphome-suitcase"), FirmwareCheck.check(image("esphome-suitcase"), "esphome-closet", known))

    @Test
    fun `a longer name containing the device's is no match`() =
        assertEquals(FirmwareCheck.Verdict.Other("esphome-suitcase-2"), FirmwareCheck.check(image("esphome-suitcase-2"), "esphome-suitcase", known))

    @Test
    fun `nothing recognisable`() = assertEquals(FirmwareCheck.Verdict.Unknown, FirmwareCheck.check(byteArrayOf(1, 2), "esphome-closet", known))

    @Test
    fun `a short device name is not found inside a longer one`() =
        assertEquals(FirmwareCheck.Verdict.Unknown, FirmwareCheck.check(image("esphome-closet"), "closet", listOf("closet")))
}
