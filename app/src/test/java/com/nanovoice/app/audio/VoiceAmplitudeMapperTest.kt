package com.nanovoice.app.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

class VoiceAmplitudeMapperTest {

    @Test
    fun `silence and ambient room noise map strictly to zero`() {
        assertEquals(0f, VoiceAmplitudeMapper.rmsToVisualAmplitude(0f), 1e-6f)
        assertEquals(0f, VoiceAmplitudeMapper.rmsToVisualAmplitude(-0.1f), 1e-6f)
        assertEquals(0f, VoiceAmplitudeMapper.rmsToVisualAmplitude(Float.NaN), 1e-6f)
        assertEquals(0f, VoiceAmplitudeMapper.dbToVisualAmplitude(-60f), 1e-6f)
        // Typical room background noise (-45 to -38 dBFS) must stay cleanly gated to 0
        assertEquals(0f, VoiceAmplitudeMapper.dbToVisualAmplitude(-45f), 1e-6f)
        assertEquals(0f, VoiceAmplitudeMapper.dbToVisualAmplitude(-42f), 1e-6f)
        assertEquals(0f, VoiceAmplitudeMapper.dbToVisualAmplitude(-38f), 1e-6f)
        assertEquals(0f, VoiceAmplitudeMapper.dbToVisualAmplitude(VoiceAmplitudeMapper.NOISE_FLOOR_DB), 1e-6f)
    }

    @Test
    fun `speech has wide dynamic contrast from soft speech to loud peaks without double compression`() {
        val roomNoiseRms = 10.0.pow(-42.0 / 20.0).toFloat()
        val softSpeechRms = 10.0.pow(-30.0 / 20.0).toFloat()
        val normalSpeechRms = 10.0.pow(-21.0 / 20.0).toFloat()
        val peakSpeechRms = 10.0.pow(-11.0 / 20.0).toFloat()

        val noiseLevel = VoiceAmplitudeMapper.rmsToVisualAmplitude(roomNoiseRms)
        val softLevel = VoiceAmplitudeMapper.rmsToVisualAmplitude(softSpeechRms)
        val normalLevel = VoiceAmplitudeMapper.rmsToVisualAmplitude(normalSpeechRms)
        val peakLevel = VoiceAmplitudeMapper.rmsToVisualAmplitude(peakSpeechRms)

        assertEquals("Room noise (-42 dB) must be gated to 0", 0f, noiseLevel, 1e-6f)
        assertTrue("Expected soft speech (-30 dB) in 0.20..0.35, got $softLevel", softLevel in 0.20f..0.35f)
        assertTrue("Expected normal speech (-21 dB) in 0.50..0.70, got $normalLevel", normalLevel in 0.50f..0.70f)
        assertTrue("Expected peak speech (-11 dB) in 0.88..0.98, got $peakLevel", peakLevel in 0.88f..0.98f)
        assertTrue(
            "Expected wide contrast between normal speech ($normalLevel) and soft speech ($softLevel)",
            (normalLevel - softLevel) >= 0.25f
        )
    }

    @Test
    fun `mapping is strictly monotonic above gate and soft-knees loud peaks without clipping above 1`() {
        var prev = 0f
        for (db in -37..0) {
            val v = VoiceAmplitudeMapper.dbToVisualAmplitude(db.toFloat())
            assertTrue("Expected monotonic increase at $db dB: $v > $prev", v > prev)
            assertTrue("Expected value <= 1f at $db dB, got $v", v <= 1f)
            prev = v
        }
        val atPeak = VoiceAmplitudeMapper.dbToVisualAmplitude(-10f)
        val veryLoud = VoiceAmplitudeMapper.dbToVisualAmplitude(-2f)
        assertTrue("Expected soft-knee headroom between -10 dB ($atPeak) and -2 dB ($veryLoud)", veryLoud > atPeak)
    }

    @Test
    fun `asymmetric smoothing rises faster on attack than it falls on decay and snaps to zero`() {
        val afterAttack = VoiceAmplitudeMapper.smooth(previous = 0f, target = 1f)
        val afterDecay = VoiceAmplitudeMapper.smooth(previous = 1f, target = 0f)
        val riseDelta = afterAttack - 0f
        val fallDelta = 1f - afterDecay

        assertEquals(VoiceAmplitudeMapper.DEFAULT_ATTACK_ALPHA, riseDelta, 1e-5f)
        assertEquals(VoiceAmplitudeMapper.DEFAULT_DECAY_ALPHA, fallDelta, 1e-5f)
        assertTrue("Expected attack ($riseDelta) > decay ($fallDelta)", riseDelta > fallDelta)

        // Decaying toward 0 should snap cleanly to exact 0f within a short pause
        var level = 1f
        repeat(15) {
            level = VoiceAmplitudeMapper.smooth(level, 0f)
        }
        assertEquals("Expected clean snap to exact 0f on pause", 0f, level, 1e-6f)
    }

    @Test
    fun `adaptive noise floor drops quickly in quiet room and rises slowly to silence noisy room`() {
        // 1. Quiet room (-55 dBFS): floor should drop quickly within ~0.5 s (25 frames)
        val quietTracker = VoiceAmplitudeMapper.AdaptiveTracker()
        repeat(25) {
            assertEquals(0f, quietTracker.processDb(-55f), 1e-5f)
        }
        assertTrue(
            "Expected noise floor to adapt down near -55 dB, got ${quietTracker.noiseFloorDb}",
            quietTracker.noiseFloorDb < -52f
        )
        // Soft whisper at -42 dBFS (12+ dB above quiet room floor) should now register cleanly!
        val whisperAmp = quietTracker.processDb(-42f)
        assertTrue("Expected soft whisper in quiet room to register (> 0.12), got $whisperAmp", whisperAmp > 0.12f)

        // 2. Noisy room / AC fan (-35 dBFS): steady background noise should adapt upward and gate to 0
        val noisyTracker = VoiceAmplitudeMapper.AdaptiveTracker()
        var lastAmp = 1f
        repeat(180) { // ~3.6 seconds of steady -35 dB AC noise
            lastAmp = noisyTracker.processDb(-35f)
        }
        assertEquals("Steady -35 dB room noise must settle cleanly to 0", 0f, lastAmp, 1e-5f)
        assertTrue(
            "Expected noise floor to adapt upward toward -35 dB, got ${noisyTracker.noiseFloorDb}",
            noisyTracker.noiseFloorDb in -42f..-34f
        )
        // Speaking at -18 dBFS in that noisy room should still drive strong visual response
        val speechInNoisyRoom = noisyTracker.processDb(-18f)
        assertTrue("Expected speech (-18 dB) in noisy room to react strongly (> 0.25), got $speechInNoisyRoom", speechInNoisyRoom > 0.25f)
    }

    @Test
    fun `adaptive tracker preserves floor during sustained speech and returns cleanly to zero on pause`() {
        val tracker = VoiceAmplitudeMapper.AdaptiveTracker(initialFloorDb = -46f)

        // 1.5 seconds (75 frames) of continuous loud speech at -18 dBFS
        var speechAmp = 0f
        repeat(75) {
            speechAmp = tracker.processDb(-18f)
        }
        assertTrue("Sustained speech should stay energetic (> 0.60), got $speechAmp", speechAmp > 0.60f)
        assertTrue(
            "Floor must not creep wildly during speech (< -42 dB), got ${tracker.noiseFloorDb}",
            tracker.noiseFloorDb < -42f
        )

        // 300 ms pause (15 frames) back at room noise (-46 dBFS) must return cleanly to 0f
        var pauseAmp = speechAmp
        repeat(15) {
            pauseAmp = tracker.processDb(-46f)
        }
        assertEquals("Pause after speech must settle cleanly to exact 0f", 0f, pauseAmp, 1e-6f)
    }
}
