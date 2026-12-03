package com.v2ray.ang.ui.mobile.compose

import androidx.compose.foundation.shape.CornerSize
import androidx.compose.ui.unit.dp
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

// SaeidNG: the iOS grouped card's corners — only the card's outer corners are rounded, so the
// rows read as one continuous card.
class IosComponentsTest {

    private val rounded = CornerSize(16.dp)
    private val square = CornerSize(0.dp)

    @Test
    fun `a lone row rounds all four corners`() {
        val shape = iosListRowShape(isFirst = true, isLast = true)
        assertEquals(rounded, shape.topStart)
        assertEquals(rounded, shape.topEnd)
        assertEquals(rounded, shape.bottomStart)
        assertEquals(rounded, shape.bottomEnd)
    }

    @Test
    fun `the first row rounds only the top corners`() {
        val shape = iosListRowShape(isFirst = true, isLast = false)
        assertEquals(rounded, shape.topStart)
        assertEquals(rounded, shape.topEnd)
        assertEquals(square, shape.bottomStart)
        assertEquals(square, shape.bottomEnd)
    }

    @Test
    fun `the last row rounds only the bottom corners`() {
        val shape = iosListRowShape(isFirst = false, isLast = true)
        assertEquals(square, shape.topStart)
        assertEquals(square, shape.topEnd)
        assertEquals(rounded, shape.bottomStart)
        assertEquals(rounded, shape.bottomEnd)
    }

    @Test
    fun `a middle row rounds no corner`() {
        val shape = iosListRowShape(isFirst = false, isLast = false)
        assertEquals(square, shape.topStart)
        assertEquals(square, shape.topEnd)
        assertEquals(square, shape.bottomStart)
        assertEquals(square, shape.bottomEnd)
    }
}
