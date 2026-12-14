package com.nanovoice.app.keyboard.swipe

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SwipeActivationPolicyTest {

    // Simulated 3x density phone (~360dp wide => ~36dp = 108px key width, ~48dp = 144px key height)
    private val density = 3f
    private val keyLeft = 200f
    private val keyTop = 100f
    private val keyRight = 308f // 108px (36dp) wide
    private val keyBottom = 244f // 144px (48dp) tall

    @Test
    fun `fast tap jitter inside the starting key never activates swipe`() {
        assertFalse(
            SwipeActivationPolicy.shouldActivateSwipe(
                downX = 250f,
                downY = 170f,
                currentX = 300f, // 50px (~16.7dp) inside same key
                currentY = 175f,
                startKeyLeft = keyLeft,
                startKeyTop = keyTop,
                startKeyRight = keyRight,
                startKeyBottom = keyBottom,
                isDifferentKey = false,
                elapsedMs = 80L,
                density = density
            )
        )
    }

    @Test
    fun `slight edge-grazing onto adjacent key during fast typing never activates swipe`() {
        // Finger lands near right edge of 'e' (x=298) and drifts 18px (6dp) onto 'r' (x=316, only 8px outside key)
        assertFalse(
            SwipeActivationPolicy.shouldActivateSwipe(
                downX = 298f,
                downY = 170f,
                currentX = 316f,
                currentY = 172f,
                startKeyLeft = keyLeft,
                startKeyTop = keyTop,
                startKeyRight = keyRight,
                startKeyBottom = keyBottom,
                isDifferentKey = true,
                elapsedMs = 70L,
                density = density
            )
        )
    }

    @Test
    fun `moderate 22dp thumb roll across edge still stays a tap and does not accidentally swipe`() {
        // Previously 15dp (45px) triggered swipe immediately; 22dp (66px) must NOT trigger swipe!
        assertFalse(
            SwipeActivationPolicy.shouldActivateSwipe(
                downX = 270f,
                downY = 170f,
                currentX = 336f, // 66px = 22dp travel, 28px (~9.3dp) outside start key
                currentY = 170f,
                startKeyLeft = keyLeft,
                startKeyTop = keyTop,
                startKeyRight = keyRight,
                startKeyBottom = keyBottom,
                isDifferentKey = true,
                elapsedMs = 60L,
                density = density
            )
        )
    }

    @Test
    fun `ultra-brief flick tap under 45ms does not prematurely trigger swipe`() {
        // 36dp (108px) in 20ms is guarded unless finger zips >= 52dp (156px)
        assertFalse(
            SwipeActivationPolicy.shouldActivateSwipe(
                downX = 250f,
                downY = 170f,
                currentX = 360f, // 110px = 36.7dp travel
                currentY = 170f,
                startKeyLeft = keyLeft,
                startKeyTop = keyTop,
                startKeyRight = keyRight,
                startKeyBottom = keyBottom,
                isDifferentKey = true,
                elapsedMs = 20L,
                density = density
            )
        )
    }

    @Test
    fun `deliberate two-letter adjacent swipe activates cleanly`() {
        // Deliberate glide from center of 'w' (254) to center of 'e' (368): 114px (38dp), 60px (20dp) outside 'w', 75ms
        assertTrue(
            SwipeActivationPolicy.shouldActivateSwipe(
                downX = 254f,
                downY = 172f,
                currentX = 368f,
                currentY = 172f,
                startKeyLeft = keyLeft,
                startKeyTop = keyTop,
                startKeyRight = keyRight,
                startKeyBottom = keyBottom,
                isDifferentKey = true,
                elapsedMs = 75L,
                density = density
            )
        )
    }

    @Test
    fun `fast deliberate multi-key swipe bypasses dwell guard`() {
        // Fast glide spanning 2 keys (180px = 60dp) in 30ms activates immediately
        assertTrue(
            SwipeActivationPolicy.shouldActivateSwipe(
                downX = 254f,
                downY = 172f,
                currentX = 434f,
                currentY = 172f,
                startKeyLeft = keyLeft,
                startKeyTop = keyTop,
                startKeyRight = keyRight,
                startKeyBottom = keyBottom,
                isDifferentKey = true,
                elapsedMs = 30L,
                density = density
            )
        )
    }

    @Test
    fun `commit path length rejects tiny paths and accepts deliberate swipes`() {
        val keyWidth = 108f // 36dp
        assertFalse(SwipeActivationPolicy.hasMinimumCommitTravel(totalPathLengthPx = 80f, startKeyWidthPx = keyWidth, density = density))
        assertTrue(SwipeActivationPolicy.hasMinimumCommitTravel(totalPathLengthPx = 120f, startKeyWidthPx = keyWidth, density = density))
    }
}
