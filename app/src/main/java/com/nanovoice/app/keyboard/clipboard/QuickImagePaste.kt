package com.nanovoice.app.keyboard.clipboard

/** The MediaStore scan and the toolbar use the same capture-time window. */
internal object QuickImagePaste {
    const val TTL_MS = 120_000L

    fun supports(accepted: Array<out String>, mime: String): Boolean =
        accepted.any { it == "*/*" || it.equals("image/*", true) || it.equals(mime, true) }

    // History is pinned-first and scans finish out of order. DATE_ADDED only has second precision.
    private val captureOrder = compareBy<ClipboardEntry> { it.timestampMs }
        .thenBy { it.sourceKey?.removePrefix("mediastore:")?.toLongOrNull() ?: 0L }

    fun select(
        history: List<ClipboardEntry>,
        nowMs: Long,
        accepted: Array<out String>,
        isPassword: Boolean,
        screenshotsEnabled: Boolean,
        textTimeMs: Long
    ): ClipboardEntry? {
        if (isPassword || accepted.isEmpty()) return null
        val newest = history.asSequence()
            .filter { it.isImage() && (screenshotsEnabled || it.sourceKey?.startsWith("clipuri:") == true) }
            .filter { it.quickPasteSuppression != QuickPasteSuppression.UNDATED }
            .filter { ClipboardHistoryStore.isClipFresh(it.timestampMs, nowMs, TTL_MS, false) }
            .maxWithOrNull(captureOrder) ?: return null

        // Check dismissal after selection so a rescan can't reveal an older screenshot instead.
        return newest.takeIf {
            it.quickPasteSuppression == null && it.timestampMs > textTimeMs &&
                supports(accepted, it.mimeType ?: "image/jpeg")
        }
    }
}
