package app.freeraven.routines

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class RoutineScheduleTest {
    private val zone = ZoneId.of("Asia/Karachi")
    private fun at(day: Int, h: Int, m: Int) = ZonedDateTime.of(2026, 11, day, h, m, 0, 0, zone) // 30 Nov 2026 is a Monday

    @Test fun dailyRunsTodayIfStillAheadOtherwiseTomorrow() {
        val r = Routine(name = "Brief", agentId = "assistant", prompt = "x", hour = 8, minute = 0)
        assertEquals(at(30, 8, 0), RoutineSchedule.next(r, at(30, 7, 59)))
        // At 08:00 exactly it already ran: next is tomorrow, 1 December.
        assertEquals(ZonedDateTime.of(2026, 12, 1, 8, 0, 0, 0, zone), RoutineSchedule.next(r, at(30, 8, 0)))
    }

    @Test fun weekdaysSkipTheWeekend() {
        val r = Routine(name = "Work", agentId = "assistant", prompt = "x", hour = 9, minute = 30, days = (1..5).toSet())
        // Friday 4 Dec 2026 at 10:00 → next is Monday 7 Dec at 09:30.
        val friday = ZonedDateTime.of(2026, 12, 4, 10, 0, 0, 0, zone)
        assertEquals(ZonedDateTime.of(2026, 12, 7, 9, 30, 0, 0, zone), RoutineSchedule.next(r, friday))
    }

    @Test fun noDaysNeverRuns() {
        assertNull(RoutineSchedule.next(Routine(name = "x", agentId = "a", prompt = "x", hour = 1, minute = 0, days = emptySet()), at(30, 0, 0)))
    }

    @Test fun descriptions() {
        val base = Routine(name = "x", agentId = "a", prompt = "x", hour = 7, minute = 5)
        assertEquals("Every day · 07:05", RoutineSchedule.describe(base))
        assertEquals("Weekdays · 07:05", RoutineSchedule.describe(base.copy(days = (1..5).toSet())))
        assertEquals("Mon, Wed · 07:05", RoutineSchedule.describe(base.copy(days = setOf(1, 3))))
    }
}
