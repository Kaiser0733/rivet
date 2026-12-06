package com.kaiser.rivet.ui

import com.kaiser.rivet.updates.ReleaseUpdate
import com.kaiser.rivet.updates.ReleaseVersion
import com.kaiser.rivet.updates.UpdateUiState
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LaunchUpdateReminderTest {
    private val today = LocalDate.of(2026, 12, 5)
    private val release = ReleaseUpdate(ReleaseVersion(2, 0, 1), 42, "https://example.test/download")
    private val available = UpdateUiState.Available(release)

    @Test fun noUpdateShowsNothing() {
        assertNull(launchUpdate(UpdateUiState.Idle, null, today))
        assertNull(launchUpdate(UpdateUiState.Checking, null, today))
        assertNull(launchUpdate(UpdateUiState.Current, null, today))
    }

    @Test fun snoozingBothTheAvailableVersionAndTodayHidesTheCard() {
        val snooze = dismissedUpdate("2.0.1", today, checked = true)
        assertEquals(UpdateReminderSnooze("2.0.1", today), snooze)
        assertNull(launchUpdate(available, snooze, today))
    }

    @Test fun snoozingYesterdayOrAnOlderVersionStillShowsTheCard() {
        assertEquals(release, launchUpdate(available, UpdateReminderSnooze("2.0.1", today.minusDays(1)), today))
        assertEquals(release, launchUpdate(available, UpdateReminderSnooze("2.0.0", today), today))
    }

    @Test fun untickedDismissalStoresNothingAndTheCardReturns() {
        val snooze = dismissedUpdate("2.0.1", today, checked = false)
        assertNull(snooze)
        assertEquals(release, launchUpdate(available, snooze, today))
    }

    @Test fun anActiveRunDelaysTheReminder() {
        assertNull(launchUpdate(available, null, today, runActive = true))
        assertEquals(release, launchUpdate(available, null, today, runActive = false))
    }
}
