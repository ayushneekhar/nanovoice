package com.nanovoice.app.audio

/**
 * Decides what one AudioRecord.read() result means for a running capture. Route changes and
 * audio-server hiccups are survivable: reopen the mic and keep the audio captured so far.
 * Only repeated failures without a single good read in between end the capture.
 */
internal class CaptureRecovery {
    enum class Action { CONSUME, RETRY, REOPEN, GIVE_UP }

    private var emptyReads = 0
    private var reopens = 0

    /** Delay before the reopen that [onRead] just asked for: 50 ms doubling to 800 ms. */
    val backoffMs: Long get() = 50L shl (reopens - 1).coerceAtLeast(0)

    fun onRead(read: Int): Action {
        if (read > 0) {
            emptyReads = 0
            reopens = 0
            return Action.CONSUME
        }
        if (read == 0 && ++emptyReads < MAX_EMPTY_READS) return Action.RETRY
        emptyReads = 0
        return if (++reopens > MAX_REOPENS) Action.GIVE_UP else Action.REOPEN
    }

    companion object {
        const val MAX_EMPTY_READS = 20
        const val MAX_REOPENS = 5
    }
}
