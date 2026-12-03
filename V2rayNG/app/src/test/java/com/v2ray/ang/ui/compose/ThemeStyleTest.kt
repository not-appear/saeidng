package com.v2ray.ang.ui.compose

import com.v2ray.ang.ui.mobile.compose.ThemeStyle
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * SaeidNG: the theme style parsing, see [ThemeStyle]. The style is stored as a string in
 * settings; an unknown value must fall back to the SaeidNG identity, never to no theme.
 */
class ThemeStyleTest {

    @Test
    fun knownValuesParse() {
        assertEquals(ThemeStyle.SAEIDNG, ThemeStyle.fromString("saeidng"))
        assertEquals(ThemeStyle.IOS, ThemeStyle.fromString("ios"))
    }

    @Test
    fun unknownAndBlankValuesFallBackToSaeidNg() {
        assertEquals(ThemeStyle.SAEIDNG, ThemeStyle.fromString("windows"))
        assertEquals(ThemeStyle.SAEIDNG, ThemeStyle.fromString(""))
        assertEquals(ThemeStyle.SAEIDNG, ThemeStyle.fromString(null))
    }

    @Test
    fun styleValuesAreDistinctAndStable() {
        assertEquals("saeidng", ThemeStyle.SAEIDNG.value)
        assertEquals("ios", ThemeStyle.IOS.value)
    }
}
