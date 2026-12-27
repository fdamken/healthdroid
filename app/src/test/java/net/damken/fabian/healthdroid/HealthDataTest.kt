package net.damken.fabian.healthdroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertNull
import org.junit.Test

class HealthDataTest {
    private val first = Server("1", "First", "https://first.example", "key")
    private val second = Server("2", "Second", "https://second.example", "key")

    @Test fun statusShowsLateAndRunningIndependently() {
        assertEquals("Late · Running", Check("job", "grace", true).displayStatus)
        assertEquals("Down", Check("job", "down", false).displayStatus)
        assertEquals("Up · Running", Check("job", "up", true).displayStatus)
        assertEquals("future", Check("job", "future", false).displayStatus)
    }

    @Test fun serverUrlRequiresHttpsAndNoCredentialsOrQuery() {
        assertEquals("https://example.com/prefix", HealthData.normalizeUrl(" https://example.com/prefix/ "))
        listOf("http://example.com", "https://user@example.com", "https://example.com/?token=x",
            "https://example.com/#fragment").forEach { url ->
            assertThrows(IllegalArgumentException::class.java) { HealthData.normalizeUrl(url) }
        }

    }

    @Test fun serverOrderCanBeChangedAndSurvivesEdits() {
        val moved = moveItem(listOf(first, second), 1, -1)
        assertEquals(listOf(second, first), moved)
        assertEquals(moved, moveItem(moved, 0, -1))
        assertEquals(moved, moveItem(moved, -1, 1))
        assertEquals(listOf(second.copy(name = "Renamed"), first),
            upsertServer(moved, second.copy(name = "Renamed")))
    }

    @Test fun unhealthyChecksComeFirstAcrossServersAndRemainStable() {
        val up = Check("healthy", "up", false)
        val late = Check("late", "grace", true)
        val down = Check("down", "down", false)
        val paused = Check("paused", "paused", false)
        val rows = widgetRows(listOf(
            Result(first, listOf(up, late), null),
            Result(second, listOf(paused, down), null)
        ))
        assertEquals(listOf("late", "down", "healthy", "paused"), rows.map { it.name })
        assertEquals(listOf("First", "Second", "First", "Second"), rows.map { it.detail })
        assertEquals("Late · Running", rows[0].check?.displayStatus)
        assertEquals(listOf("down", "late", "paused", "healthy"), widgetRows(listOf(
            Result(second, listOf(paused, down), null),
            Result(first, listOf(up, late), null)
        )).map { it.name })
    }

    @Test fun serverErrorsAndEmptyProjectsRemainVisible() {
        val rows = widgetRows(listOf(Result(first, emptyList(), "HTTP 401"), Result(second, emptyList(), null)))
        assertEquals(listOf("HTTP 401", "No checks"), rows.map { it.detail })
        assertEquals(listOf(true, false), rows.map { it.error })
    }

    @Test fun scheduledStatusTimesUseTheCorrectDeadline() {
        val now = parseTimestamp("2025-02-03T11:00:00+00:00")!!
        val start = parseTimestamp("2025-02-03T10:00:00+00:00")!!
        assertEquals(start, scheduledSince("grace", false, "2025-02-03T11:00:00+01:00", 600, now))
        assertEquals(start + 600_000, scheduledSince("down", true, "2025-02-03T10:00:00Z", 600, now))
        assertNull(scheduledSince("grace", true, "2025-02-03T10:00:00Z", 600, now))
        assertNull(scheduledSince("down", false, null, 600, now))
        assertNull(scheduledSince("down", false, "2025-02-03T10:00:00Z", null, now))
        assertNull(scheduledSince("grace", false, "2025-02-03T12:00:00Z", 600, now))
        assertNull(parseTimestamp("not-a-date"))
    }

    @Test fun relativeAgeUsesElapsedMinutesHoursAndDays() {
        val now = 200_000_000L
        assertEquals(RelativeAge(AgeUnit.NOW, 0), relativeAge(now - 59_999, now))
        assertEquals(RelativeAge(AgeUnit.MINUTES, 1), relativeAge(now - 60_000, now))
        assertEquals(RelativeAge(AgeUnit.MINUTES, 59), relativeAge(now - 3_599_999, now))
        assertEquals(RelativeAge(AgeUnit.HOURS, 1), relativeAge(now - 3_600_000, now))
        assertEquals(RelativeAge(AgeUnit.DAYS, 1), relativeAge(now - 86_400_000, now))
        assertEquals(RelativeAge(AgeUnit.DAYS, 2), relativeAge(now - 172_800_000, now))
        assertNull(relativeAge(now + 1, now))
    }
}
