package dev.jbrio.lightmaps.backend

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CarMapInputPolicyTest {
    @Test
    fun `valid scroll passes through and oversized or non-finite values are rejected`() {
        assertEquals(CarMapInputPolicy.Scroll(0.25, -0.5), CarMapInputPolicy.scroll(0.25f, -0.5f))
        assertEquals(CarMapInputPolicy.Scroll(2.0, -2.0), CarMapInputPolicy.scroll(2f, -2f))
        assertNull(CarMapInputPolicy.scroll(Float.NaN, 0.1f))
        assertNull(CarMapInputPolicy.scroll(0.1f, Float.POSITIVE_INFINITY))
        assertNull(CarMapInputPolicy.scroll(2.01f, 0f))
        assertNull(CarMapInputPolicy.scroll(0f, -2.01f))
    }

    @Test
    fun `viewport validates bounds and rejects tiny or non-finite rectangles`() {
        assertEquals(
            CarMapInputPolicy.Viewport(0.1f, 0.3f, 0.9f, 0.8f),
            CarMapInputPolicy.viewport(0.1f, 0.3f, 0.9f, 0.8f),
        )
        assertNull(CarMapInputPolicy.viewport(Float.NaN, 0.3f, 0.9f, 0.8f))
        assertNull(CarMapInputPolicy.viewport(0.1f, Float.POSITIVE_INFINITY, 0.9f, 0.8f))
        assertNull(CarMapInputPolicy.viewport(-0.01f, 0.3f, 0.9f, 0.8f))
        assertNull(CarMapInputPolicy.viewport(0.1f, 0.3f, 1.01f, 0.8f))
        assertNull(CarMapInputPolicy.viewport(0.1f, 0.3f, 0.14f, 0.8f))
        assertNull(CarMapInputPolicy.viewport(0.1f, 0.3f, 0.9f, 0.34f))
    }

    @Test
    fun `scale validates factor and clamps focus`() {
        assertEquals(CarMapInputPolicy.Scale(2f, 0.25f, 0.75f), CarMapInputPolicy.scale(2f, 0.25f, 0.75f))
        assertEquals(CarMapInputPolicy.Scale(2f, 0f, 1f), CarMapInputPolicy.scale(2f, -1f, 4f))
        assertNull(CarMapInputPolicy.scale(Float.NaN, 0.5f, 0.5f))
        assertNull(CarMapInputPolicy.scale(0f, 0.5f, 0.5f))
        assertNull(CarMapInputPolicy.scale(4.01f, 0.5f, 0.5f))
        assertNull(CarMapInputPolicy.scale(2f, Float.POSITIVE_INFINITY, 0.5f))
    }
}
