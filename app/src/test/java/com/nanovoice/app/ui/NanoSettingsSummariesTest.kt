package com.nanovoice.app.ui

import com.nanovoice.app.asr.EngineState
import com.nanovoice.app.asr.TranscriptionResult
import com.nanovoice.app.data.AppSettings
import com.nanovoice.app.data.HapticStyle
import com.nanovoice.app.data.KeyboardAlignment
import com.nanovoice.app.data.LanguageOption
import com.nanovoice.app.data.ModelSpec
import com.nanovoice.app.data.TranscriptMode
import com.nanovoice.app.download.DownloadState
import com.nanovoice.app.update.ReleaseInfo
import com.nanovoice.app.update.UpdateState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt

class NanoSettingsSummariesTest {

    private fun sampleRelease(tag: String = "v2.6.0") = ReleaseInfo(
        tagName = tag,
        versionName = tag.removePrefix("v"),
        releaseNotes = "Bug fixes",
        apkUrl = "https://example.com/nanovoice.apk",
        apkSizeBytes = 14_000_000L,
        sha256Url = null,
        htmlUrl = "https://example.com/releases/$tag"
    )

    @Test
    fun `essential setup tracks all 4 items and completes cleanly`() {
        val none = NanoSettingsSummaries.computeEssentialSetup(
            status = SetupStatus(),
            downloadState = DownloadState.NotDownloaded()
        )
        assertEquals(0, none.completedCount)
        assertEquals(4, none.totalCount)
        assertFalse(none.isComplete)
        assertEquals(4, none.missingItems.size)

        val partial = NanoSettingsSummaries.computeEssentialSetup(
            status = SetupStatus(hasMicPermission = true, isImeEnabled = true, isImeSelected = false),
            downloadState = DownloadState.Ready
        )
        assertEquals(3, partial.completedCount)
        assertFalse(partial.isComplete)
        assertEquals(listOf("Select keyboard"), partial.missingItems)

        val complete = NanoSettingsSummaries.computeEssentialSetup(
            status = SetupStatus(
                hasMicPermission = true,
                isImeEnabled = true,
                isImeSelected = true,
                hasPhotosPermission = false,
                isRecognitionServiceSelected = false
            ),
            downloadState = DownloadState.Ready
        )
        assertEquals(4, complete.completedCount)
        assertTrue(complete.isComplete)
        assertTrue(complete.missingItems.isEmpty())
    }

    @Test
    fun `home status card enforces strict priority setup then update then ready`() {
        val readyStatus = SetupStatus(hasMicPermission = true, isImeEnabled = true, isImeSelected = true)
        val release = sampleRelease("v2.6.0")

        // 1. Setup incomplete beats update available
        val state1 = NanoSettingsSummaries.resolveHomeStatusCard(
            status = SetupStatus(hasMicPermission = true),
            downloadState = DownloadState.NotDownloaded(),
            engineState = EngineState.UNLOADED,
            updateState = UpdateState.UpdateAvailable("2.5.0", release),
            lastResult = null
        )
        assertTrue(state1 is HomeStatusCardState.SetupIncomplete)
        assertEquals(1, (state1 as HomeStatusCardState.SetupIncomplete).progress.completedCount)

        // 2. Update available beats ready when setup complete
        val state2 = NanoSettingsSummaries.resolveHomeStatusCard(
            status = readyStatus,
            downloadState = DownloadState.Ready,
            engineState = EngineState.UNLOADED,
            updateState = UpdateState.UpdateAvailable("2.5.0", release),
            lastResult = null
        )
        assertTrue(state2 is HomeStatusCardState.UpdatePending)
        assertEquals("v2.6.0", (state2 as HomeStatusCardState.UpdatePending).release.tagName)

        // 3. Ready shows model size + idle RAM + RTF when benchmarked
        val state3 = NanoSettingsSummaries.resolveHomeStatusCard(
            status = readyStatus,
            downloadState = DownloadState.Ready,
            engineState = EngineState.UNLOADED,
            updateState = UpdateState.UpToDate("2.5.0", "2.5.0"),
            lastResult = TranscriptionResult(
                text = "hello world",
                inferenceMs = 240L,
                modelLoadMs = 0L,
                audioDurationMs = 2000L,
                tokenCount = 2
            )
        )
        assertTrue(state3 is HomeStatusCardState.Ready)
        val line = (state3 as HomeStatusCardState.Ready).summaryLine
        assertTrue(line.contains("MB"))
        assertTrue(line.contains("Idle 0 MB"))
        assertTrue(line.contains("RTF 0.12"))
    }

    @Test
    fun `dynamic route summaries reflect live settings`() {
        val defaults = AppSettings()
        val expectedMb = (ModelSpec.TOTAL_BYTES / (1024f * 1024f)).roundToInt()
        assertEquals("Autocorrect · Swipe · Hinglish", NanoSettingsSummaries.typingSummary(defaults))
        assertEquals("88% height · Sharp Click · Numbers", NanoSettingsSummaries.layoutAndFeelSummary(defaults))
        assertEquals("Live · Clean · AUTO", NanoSettingsSummaries.voiceSummary(defaults))
        assertEquals("Ready · $expectedMb MB", NanoSettingsSummaries.speechModelSummary(DownloadState.Ready))
        assertEquals("Not downloaded", NanoSettingsSummaries.speechModelSummary(DownloadState.NotDownloaded()))

        val custom = defaults.copy(
            autocorrectEnabled = false,
            swipeToTypeEnabled = false,
            hinglishEnabled = false,
            predictionsEnabled = false,
            keyboardHeightPercent = 95,
            hapticEnabled = false,
            showNumberRow = false,
            liveStreamingDictation = false,
            transcriptMode = TranscriptMode.VERBATIM,
            language = LanguageOption.EN
        )
        assertEquals("All off", NanoSettingsSummaries.typingSummary(custom))
        assertEquals("95% height · Haptics off", NanoSettingsSummaries.layoutAndFeelSummary(custom))
        assertEquals("On stop · Verbatim · EN", NanoSettingsSummaries.voiceSummary(custom))
    }

    @Test
    fun `contextual reset detects customized size or alignment`() {
        val defaults = AppSettings()
        assertFalse(NanoSettingsSummaries.isKeyboardSizeCustomized(defaults))
        assertTrue(NanoSettingsSummaries.isKeyboardSizeCustomized(defaults.copy(keyboardHeightPercent = 95)))
        assertTrue(NanoSettingsSummaries.isKeyboardSizeCustomized(defaults.copy(keyboardWidthPercent = 90)))
        assertTrue(NanoSettingsSummaries.isKeyboardSizeCustomized(defaults.copy(keyboardAlignment = KeyboardAlignment.LEFT)))
    }

    @Test
    fun `about summary reflects update or remaining checklist items`() {
        val allSet = SetupStatus(
            hasMicPermission = true,
            hasPhotosPermission = true,
            isImeEnabled = true,
            isImeSelected = true,
            isRecognitionServiceSelected = true
        )
        assertEquals(
            "v2.5.0 · All set",
            NanoSettingsSummaries.aboutSummary("2.5.0", allSet, UpdateState.Idle)
        )
        assertEquals(
            "v2.5.0 · 2 remaining",
            NanoSettingsSummaries.aboutSummary(
                "2.5.0",
                allSet.copy(hasPhotosPermission = false, isRecognitionServiceSelected = false),
                UpdateState.Idle
            )
        )
        assertEquals(
            "v2.5.0 · v2.6.0 available",
            NanoSettingsSummaries.aboutSummary(
                "2.5.0",
                allSet,
                UpdateState.UpdateAvailable("2.5.0", sampleRelease("v2.6.0"))
            )
        )
    }

    @Test
    fun `five focused sub-routes plus home are registered`() {
        assertEquals(6, NanoRoute.entries.size)
        assertEquals(
            listOf(
                NanoRoute.Home,
                NanoRoute.Typing,
                NanoRoute.LayoutAndFeel,
                NanoRoute.Voice,
                NanoRoute.SpeechModel,
                NanoRoute.About
            ),
            NanoRoute.entries
        )
    }

    @Test
    fun `haptic style summaries stay concise and jargon-free`() {
        HapticStyle.entries.forEach { style ->
            val summary = NanoSettingsSummaries.hapticStyleSummary(style)
            assertTrue("Expected concise summary for $style: $summary", summary.length <= 45)
            assertFalse(summary.contains("PRIMITIVE", ignoreCase = true))
            assertFalse(summary.contains("EFFECT_", ignoreCase = true))
        }
    }
}
