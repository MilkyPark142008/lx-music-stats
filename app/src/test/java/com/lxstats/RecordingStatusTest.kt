package com.lxstats

import org.junit.Assert.*
import org.junit.Test

class RecordingStatusTest {
    private fun live(state: String = "PLAYING", connected: Boolean = true, countedAt: Long = 100_000L) =
        LiveRow(1000L, connected, state, "Title", "Artist", 1000L, "pkg", 10000L, 1000L,
            1f, "", writtenAt = 101_000L, countedAt = countedAt)

    @Test fun staleServiceMustNotAppearAsPausedOrRecording() {
        assertEquals(RecordingStatus.State.OFFLINE, RecordingStatus.resolve(live(), false, 101_000L))
        assertEquals(RecordingStatus.State.OFFLINE, RecordingStatus.resolve(null, true, 101_000L))
        assertEquals(RecordingStatus.State.OFFLINE, RecordingStatus.resolve(live("SERVICE_STOPPED"), true, 101_000L))
    }
    @Test fun mediaAccessAndEffectiveCountingAreSeparate() {
        assertEquals(RecordingStatus.State.UNAVAILABLE, RecordingStatus.resolve(live(connected = false), true, 101_000L))
        assertEquals(RecordingStatus.State.RECORDING, RecordingStatus.resolve(live(), true, 105_000L))
        assertEquals(RecordingStatus.State.NOT_ADVANCING, RecordingStatus.resolve(live(), true, 105_001L))
        assertEquals(RecordingStatus.State.STARTING, RecordingStatus.resolve(live(countedAt = 0L), true, 101_000L))
        assertEquals(RecordingStatus.State.NOT_ADVANCING, RecordingStatus.resolve(live(), true, 99_000L))
    }
    @Test fun pauseBufferAndWaitingMustNotBeReportedAsRecording() {
        assertEquals(RecordingStatus.State.PAUSED, RecordingStatus.resolve(live("PAUSED"), true, 101_000L))
        assertEquals(RecordingStatus.State.PAUSED, RecordingStatus.resolve(live("STOPPED"), true, 101_000L))
        assertEquals(RecordingStatus.State.BUFFERING, RecordingStatus.resolve(live("BUFFERING"), true, 101_000L))
        assertEquals(RecordingStatus.State.WAITING, RecordingStatus.resolve(live("NONE"), true, 101_000L))
        assertEquals(RecordingStatus.State.UNAVAILABLE, RecordingStatus.resolve(live("ERROR"), true, 101_000L))
    }
}
