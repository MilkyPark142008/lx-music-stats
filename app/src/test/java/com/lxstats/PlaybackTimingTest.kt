package com.lxstats

import org.junit.Assert.*
import org.junit.Test

class PlaybackTimingTest {
    private fun interval(
        dt: Long = 1000L, previous: Long = 10_000L, pos: Long = 11_000L,
        speed: Float = 1f, duration: Long = 180_000L, wasPlaying: Boolean = true,
        wasStopped: Boolean = false, playing: Boolean = true, changed: Boolean = false
    ) = PlaybackTiming.interval(dt, previous, pos, speed, duration, wasPlaying, wasStopped, playing, changed)

    @Test fun normalBackgroundPlaybackCountsRealTime() { assertEquals(1000L, interval().elapsedMs) }
    @Test fun doubleSpeedDoesNotDoubleDuration() { assertEquals(1000L, interval(pos = 12_000L, speed = 2f).elapsedMs) }
    @Test fun newTrackDoesNotInheritPreviousInterval() { assertEquals(0L, interval(changed = true).elapsedMs) }
    @Test fun pauseDoesNotCount() { assertEquals(0L, interval(playing = false).elapsedMs) }
    @Test fun resumeDoesNotCountPausedInterval() { assertEquals(0L, interval(wasPlaying = false).elapsedMs) }
    @Test fun seekingForwardDoesNotCount() { assertEquals(0L, interval(pos = 80_000L).elapsedMs) }
    @Test fun seekingBackwardDoesNotCountAsRepeat() {
        val result = interval(pos = 1000L)
        assertEquals(0L, result.elapsedMs)
        assertFalse(result.restarted)
    }
    @Test fun repeatAtEndStartsNewPlay() {
        val result = interval(previous = 179_000L, pos = 0L)
        assertTrue(result.restarted)
        assertEquals(0L, result.elapsedMs)
    }
    @Test fun stoppedAtEndThenRepeatStartsNewPlay() {
        assertTrue(interval(previous = 180_000L, pos = 300L, wasPlaying = false, wasStopped = true).restarted)
    }
    @Test fun frozenProcessDoesNotInventListeningTime() {
        assertEquals(0L, interval(dt = 60_000L, pos = 70_000L).elapsedMs)
    }
    @Test fun unknownPositionStillCountsOrdinaryPlayback() {
        assertEquals(1000L, interval(previous = -1L, pos = -1L).elapsedMs)
    }
    @Test fun unknownPositionIsNotExtrapolated() {
        assertEquals(-1L, PlaybackTiming.position(-1L, 1000L, 10_000L, true, 1f, 180_000L))
    }
    @Test fun zeroAndInvalidSpeedDoNotCount() {
        assertEquals(0L, interval(speed = 0f).elapsedMs)
        assertEquals(0L, interval(speed = Float.NaN).elapsedMs)
        assertEquals(0L, interval(speed = -1f).elapsedMs)
    }
    @Test fun stalePlayingAtEndDoesNotCountForever() {
        assertEquals(0L, interval(previous = 180_000L, pos = 180_000L).elapsedMs)
    }
    @Test fun lastPartialSecondOnlyCountsRemainingTime() {
        assertEquals(500L, interval(previous = 179_500L, pos = 180_000L).elapsedMs)
        assertEquals(250L, interval(previous = 179_500L, pos = 180_000L, speed = 2f).elapsedMs)
    }
    @Test fun frozenKnownPositionDoesNotCount() {
        assertEquals(0L, interval(previous = 10_000L, pos = 10_000L).elapsedMs)
    }
    @Test fun positionExtrapolationCannotOverflowToZero() {
        assertEquals(Long.MAX_VALUE, PlaybackTiming.position(Long.MAX_VALUE - 100L,
            1000L, 2000L, true, 1f, 0L))
    }
    @Test fun smallBackwardSeekDoesNotCount() {
        assertEquals(0L, interval(previous = 10_000L, pos = 9500L).elapsedMs)
    }
    @Test fun slowSpeedStillCountsRealTime() {
        assertEquals(1000L, interval(pos = 10_500L, speed = 0.5f).elapsedMs)
    }
    @Test fun zeroIntervalDoesNotCount() {
        assertEquals(0L, interval(dt = 0L).elapsedMs)
    }
    @Test fun pausedPositionDoesNotAdvance() {
        assertEquals(5000L, PlaybackTiming.position(5000L, 1000L, 10_000L, false, 1f, 180_000L))
    }
    @Test fun playingPositionExtrapolatesButStopsAtDuration() {
        assertEquals(7000L, PlaybackTiming.position(5000L, 1000L, 2000L, true, 2f, 180_000L))
        assertEquals(180_000L, PlaybackTiming.position(179_000L, 1000L, 3000L, true, 1f, 180_000L))
    }
}