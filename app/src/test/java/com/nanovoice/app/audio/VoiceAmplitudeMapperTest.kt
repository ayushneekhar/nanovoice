package com.nanovoice.app.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

class VoiceAmplitudeMapperTest {

    @Test
    fun `noise floor and silence map cleanly to zero`() {
        assertEquals(0f, VoiceAmplitudeMapper.rmsToVisualAmplitude(0f), 1e-6f)
        assertEquals(0f, VoiceAmplitudeMapper.rmsToVisualAmplitude(-0.1f), 1e-6f)
        assertEquals(0f, VoiceAmplitudeMapper.rmsToVisualAmplitude(Float.NaN), 1e-6f)
        assertEquals(0f, VoiceAmplitudeMapper.dbToVisualAmplitude(-60f), 1e-6f)
        assertEquals(0f, VoiceAmplitudeMapper.dbToVisualAmplitude(VoiceAmplitudeMapper.NOISE_FLOOR_DB), 1e-6f)
    }

    @Test
    fun `normal conversational speech drives responsive mid-to-high visual range`() {
        // -36 dBFS (soft speech) and -24 dBFS (normal conversational speech)
        val softSpeechRms = 10.0.pow(-36.0 / 20.0).toFloat()
        val normalSpeechRms = 10.0.pow(-24.0 / 20.0).toFloat()
        val peakSpeechRms = 10.0.pow(-14.0 / 20.0).toFloat()

        val softLevel = VoiceAmplitudeMapper.rmsToVisualAmplitude(softSpeechRms)
        val normalLevel = VoiceAmplitudeMapper.rmsToVisualAmplitude(normalSpeechRms)
        val peakLevel = VoiceAmplitudeMapper.rmsToVisualAmplitude(peakSpeechRms)

        assertTrue("Expected soft speech (-36 dB) in 0.40..0.60, got $softLevel", softLevel in 0.40f..0.60f)
        assertTrue("Expected normal speech (-24 dB) in 0.70..0.85, got $normalLevel", normalLevel in 0.70f..0.85f)
        assertTrue("Expected peak speech (-14 dB) in 0.90..0.99, got $peakLevel", peakLevel in 0.90f..0.99f)
    }

    @Test
    fun `mapping is strictly monotonic across speech range and soft-knees loud peaks without clipping above 1`() {
        var prev = 0f
        for (db in -51..0) {
            val v = VoiceAmplitudeMapper.dbToVisualAmplitude(db.toFloat())
            assertTrue("Expected monotonic increase at $db dB: $v > $prev", v > prev)
            assertTrue("Expected value <= 1f at $db dB, got $v", v <= 1f)
            prev = v
        }
        // Soft-knee should keep -6 dB distinct from -14 dB rather than flat-topping hard
        val atPeak = VoiceAmplitudeMapper.dbToVisualAmplitude(-14f)
        val veryLoud = VoiceAmplitudeMapper.dbToVisualAmplitude(-6f)
        assertTrue("Expected soft-knee headroom between -14 dB ($atPeak) and -6 dB ($veryLoud)", veryLoud > atPeak)
    }

    @Test
    fun `asymmetric smoothing rises faster on attack than it falls on decay`() {
        val afterAttack = VoiceAmplitudeMapper.smooth(previous = 0f, target = 1f)
        val afterDecay = VoiceAmplitudeMapper.smooth(previous = 1f, target = 0f)
        val riseDelta = afterAttack - 0f
        val fallDelta = 1f - afterDecay

        assertEquals(VoiceAmplitudeMapper.DEFAULT_ATTACK_ALPHA, riseDelta, 1e-5f)
        assertEquals(VoiceAmplitudeMapper.DEFAULT_DECAY_ALPHA, fallDelta, 1e-5f)
        assertTrue("Expected attack ($riseDelta) > decay ($fallDelta)", riseDelta > fallDelta)
    }
}
