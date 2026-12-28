package com.ray.flowmeter.familysync

import org.junit.Assert.assertEquals
import org.junit.Test

class DeveloperTapUnlockTrackerTest {

    @Test
    fun `unlocks only on 7 quick taps and counts down from tap 3`() {
        val tracker = DeveloperTapUnlockTracker()
        assertEquals(VersionTapResult.Quiet, tracker.onTap(1000L, isAlreadyUnlocked = false))
        assertEquals(VersionTapResult.Quiet, tracker.onTap(1200L, isAlreadyUnlocked = false))
        assertEquals(VersionTapResult.Countdown(4), tracker.onTap(1400L, isAlreadyUnlocked = false))
        assertEquals(VersionTapResult.Countdown(3), tracker.onTap(1600L, isAlreadyUnlocked = false))
        assertEquals(VersionTapResult.Countdown(2), tracker.onTap(1800L, isAlreadyUnlocked = false))
        assertEquals(VersionTapResult.Countdown(1), tracker.onTap(2000L, isAlreadyUnlocked = false))
        assertEquals(VersionTapResult.UnlockedNow, tracker.onTap(2200L, isAlreadyUnlocked = false))
    }

    @Test
    fun `resets tap streak when gap exceeds 2 seconds and reports AlreadyUnlocked once unlocked`() {
        val tracker = DeveloperTapUnlockTracker()
        tracker.onTap(1000L, isAlreadyUnlocked = false)
        tracker.onTap(1200L, isAlreadyUnlocked = false)
        assertEquals(VersionTapResult.Countdown(4), tracker.onTap(1400L, isAlreadyUnlocked = false))

        // Pause longer than 2000ms -> streak resets to tap 1
        assertEquals(VersionTapResult.Quiet, tracker.onTap(4000L, isAlreadyUnlocked = false))
        assertEquals(VersionTapResult.Quiet, tracker.onTap(4200L, isAlreadyUnlocked = false))
        assertEquals(VersionTapResult.Countdown(4), tracker.onTap(4400L, isAlreadyUnlocked = false))

        // Once unlocked, subsequent taps report AlreadyUnlocked
        assertEquals(VersionTapResult.AlreadyUnlocked, tracker.onTap(4600L, isAlreadyUnlocked = true))
    }
}
