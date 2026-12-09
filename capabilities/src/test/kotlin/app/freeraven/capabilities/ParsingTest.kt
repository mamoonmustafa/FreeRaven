package app.freeraven.capabilities

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class ParsingTest {
    @Test fun clockTimes() {
        assertEquals(7 to 30, Parsing.clockTime("07:30"))
        assertEquals(7 to 30, Parsing.clockTime("7.30"))
        assertEquals(19 to 30, Parsing.clockTime("19h30"))
        assertEquals(18 to 45, Parsing.clockTime("6:45 pm"))
        assertEquals(19 to 0, Parsing.clockTime("7pm"))
        assertEquals(0 to 15, Parsing.clockTime("12:15 am"))
        assertEquals(12 to 0, Parsing.clockTime("12 p.m."))
        assertNull(Parsing.clockTime("25:00"))
        assertNull(Parsing.clockTime("13 pm"))
        assertNull(Parsing.clockTime("7:75"))
        assertNull(Parsing.clockTime("tomorrow"))
    }

    @Test fun durations() {
        assertEquals(600, Parsing.durationSeconds("10m"))
        assertEquals(5400, Parsing.durationSeconds("1h30m"))
        assertEquals(5400, Parsing.durationSeconds("1 hour and 30 minutes"))
        assertEquals(5400, Parsing.durationSeconds("1.5 hours"))
        assertEquals(90, Parsing.durationSeconds("90s"))
        assertEquals(90, Parsing.durationSeconds("90"))
        assertEquals(300, Parsing.durationSeconds("5 minutes"))
        assertEquals(300, Parsing.durationSeconds("05:00"))
        assertEquals(3723, Parsing.durationSeconds("1:02:03"))
        assertNull(Parsing.durationSeconds("a while"))
        assertNull(Parsing.durationSeconds("10 m and cake"))
        assertNull(Parsing.durationSeconds("0"))
        assertEquals("1 hour 30 minutes", Parsing.describeSeconds(5400))
        assertEquals("1 minute 1 second", Parsing.describeSeconds(61))
    }

    @Test fun weekDays() {
        assertEquals(listOf(Calendar.MONDAY, Calendar.WEDNESDAY, Calendar.FRIDAY), Parsing.weekDays("mon,wed,fri"))
        assertEquals(listOf(Calendar.MONDAY, Calendar.TUESDAY), Parsing.weekDays("Monday Tuesday"))
        assertEquals(5, Parsing.weekDays("weekdays")?.size)
        assertEquals(7, Parsing.weekDays("every day")?.size)
        assertNull(Parsing.weekDays("mon,someday"))
    }

    @Test fun phoneNumbersOnly() {
        assertEquals("+34600123456", Parsing.phoneNumber("+34 600 123 456"))
        assertEquals("02079460000", Parsing.phoneNumber("(020) 7946-0000"))
        assertEquals("112", Parsing.phoneNumber("112"))
        assertNull(Parsing.phoneNumber("Ana"))
        assertNull(Parsing.phoneNumber("mum"))
        assertNull(Parsing.phoneNumber("*#06#"))      // MMI codes never
        assertNull(Parsing.phoneNumber("600 123 456; 700"))
        assertNull(Parsing.phoneNumber("12"))
        assertNull(Parsing.phoneNumber("+1 234 567 890 123 456 789"))
    }

    @Test fun daysAndDateTimes() {
        val today = java.time.LocalDate.of(2026, 11, 27) // a Friday
        assertEquals(today, Parsing.day("today", today))
        assertEquals(today.plusDays(1), Parsing.day("Tomorrow", today))
        assertEquals(today, Parsing.day("friday", today))
        assertEquals(java.time.LocalDate.of(2026, 12, 1), Parsing.day("next tuesday", today))
        assertEquals(java.time.LocalDate.of(2026, 12, 1), Parsing.day("Tue", today))
        assertEquals(java.time.LocalDate.of(2026, 12, 24), Parsing.day("2026-12-24", today))
        assertNull(Parsing.day("someday", today))

        assertEquals(java.time.LocalDateTime.of(2026, 12, 1, 14, 30), Parsing.dateTime("2026-12-01 14:30", today))
        assertEquals(java.time.LocalDateTime.of(2026, 12, 1, 14, 30), Parsing.dateTime("2026-12-01T14:30", today))
        assertEquals(java.time.LocalDateTime.of(2026, 11, 28, 9, 0), Parsing.dateTime("tomorrow 9am", today))
        assertEquals(java.time.LocalDateTime.of(2026, 12, 1, 18, 30), Parsing.dateTime("Tuesday at 6:30 pm", today))
        assertNull(Parsing.dateTime("2026-12-01", today)) // a date alone is an all-day event
        assertNull(Parsing.dateTime("tomorrow later", today))
    }

    @Test fun appMatching() {
        val apps = listOf("Spotify" to 1, "Spotify Kids" to 2, "Google Maps" to 3, "Maps.me" to 4, "Camera" to 5)
        assertEquals(listOf(1), Parsing.bestApps("spotify", apps).map { it.second })
        assertEquals(listOf(3), Parsing.bestApps("google maps", apps).map { it.second })
        assertEquals(listOf(4), Parsing.bestApps("maps me", apps).map { it.second })
        assertEquals(listOf(3, 4), Parsing.bestApps("maps", apps).map { it.second })
        assertEquals(emptyList<Int>(), Parsing.bestApps("telegram", apps).map { it.second })
        assertEquals(emptyList<Int>(), Parsing.bestApps("  ", apps).map { it.second })
    }

    private val weekdays = listOf(Calendar.MONDAY, Calendar.TUESDAY, Calendar.WEDNESDAY, Calendar.THURSDAY, Calendar.FRIDAY)

    @Test fun weekDayRangesAreNeverShortened() {
        assertEquals(weekdays, Parsing.weekDays("mon-fri"))
        assertEquals(weekdays, Parsing.weekDays("Monday to Friday"))
        assertEquals(weekdays, Parsing.weekDays("mon – fri"))
        assertEquals(listOf(Calendar.FRIDAY, Calendar.SATURDAY, Calendar.SUNDAY, Calendar.MONDAY), Parsing.weekDays("fri-mon"))
        assertEquals(listOf(Calendar.MONDAY, Calendar.WEDNESDAY), Parsing.weekDays("mondays and wednesdays"))
        assertEquals(listOf(Calendar.TUESDAY, Calendar.THURSDAY), Parsing.weekDays("tues, thurs"))
        assertNull(Parsing.weekDays("sunny days"))
        assertNull(Parsing.weekDays("mon-someday"))
    }

    @Test fun lastNextAndPastWeekdays() {
        val fri = java.time.LocalDate.of(2026, 11, 27) // a Friday
        assertEquals(fri.plusDays(7), Parsing.day("next friday", fri))
        assertEquals(fri.minusDays(7), Parsing.day("last friday", fri))
        assertEquals(java.time.LocalDate.of(2026, 11, 23), Parsing.day("monday", fri, past = true))
        assertEquals(java.time.LocalDate.of(2026, 11, 30), Parsing.day("monday", fri))
        assertEquals(fri, Parsing.day("friday", fri, past = true))
    }

    @Test fun dateTimeWithSeveralWordDays() {
        val fri = java.time.LocalDate.of(2026, 11, 27)
        assertEquals(java.time.LocalDateTime.of(2026, 12, 4, 18, 0), Parsing.dateTime("next friday at 6pm", fri))
        assertEquals(java.time.LocalDateTime.of(2026, 11, 30, 9, 30), Parsing.dateTime("on monday 9:30", fri))
        assertEquals(java.time.LocalDateTime.of(2026, 11, 28, 7, 0), Parsing.dateTime("tomorrow 7 am", fri))
        assertEquals(java.time.LocalDateTime.of(2026, 12, 1, 14, 30), Parsing.dateTime("2026-12-01 14:30", fri))
        assertNull(Parsing.dateTime("next friday", fri))
        assertEquals(true, Parsing.isRelativeDay("friday 9am"))
        assertEquals(false, Parsing.isRelativeDay("2026-11-27 09:00"))
    }

    @Test fun photoDateBoundsLookBack() {
        val fri = java.time.LocalDate.of(2026, 11, 27)
        val b = { t: String, end: Boolean -> app.freeraven.capabilities.tools.GallerySearchTool.dateBound(t, fri, end) }
        assertEquals(java.time.LocalDate.of(2026, 11, 23), b("monday", false)) // the Monday just gone, not the next one
        assertEquals(java.time.LocalDate.of(2026, 11, 24), b("monday", true))
        assertEquals(java.time.LocalDate.of(2026, 11, 16), b("last week", false))
        assertEquals(java.time.LocalDate.of(2026, 11, 23), b("last week", true))
        assertEquals(java.time.LocalDate.of(2026, 10, 1), b("last month", false))
        assertEquals(java.time.LocalDate.of(2026, 11, 1), b("last month", true))
        assertEquals(java.time.LocalDate.of(2026, 10, 29), b("past 30 days", false))
        assertEquals(java.time.LocalDate.of(2025, 1, 1), b("last year", false))
        assertEquals(java.time.LocalDate.of(2024, 7, 1), b("2024-06", true))
        assertNull(b("someday", false))
    }

    @Test fun alarmTimesInWords() {
        val morning = java.time.LocalDateTime.of(2026, 11, 28, 6, 0)
        val evening = java.time.LocalDateTime.of(2026, 11, 28, 22, 10)
        assertEquals(Parsing.AlarmTime(7, 30), Parsing.alarmTime("07:30", evening))
        assertEquals(Parsing.AlarmTime(22, 30), Parsing.alarmTime("in 20 minutes", evening))
        assertEquals(Parsing.AlarmTime(0, 10), Parsing.alarmTime("in 2 hours", evening))
        assertEquals(Parsing.AlarmTime(23, 0), Parsing.alarmTime("tonight at 11", morning))
        assertEquals(Parsing.AlarmTime(7, 0), Parsing.alarmTime("tomorrow 7am", evening))
        assertEquals(Parsing.AlarmTime(7, 0), Parsing.alarmTime("7am tomorrow", evening))
        // Said at 6:00, the clock app would ring today at 7: flagged, not silently wrong.
        assertEquals(Parsing.AlarmTime(7, 0, tomorrowButToday = true), Parsing.alarmTime("tomorrow at 7am", morning))
        assertNull(Parsing.alarmTime("someday", morning))
        assertNull(Parsing.alarmTime("in 3 days", morning))
    }

    @Test fun phoneNumbersMatchHoweverTheyWereSaved() {
        val keys = setOf(Parsing.numberKey("+34 600 123 456"))
        assertTrue(Parsing.sameNumber("600123456", keys))
        assertTrue(Parsing.sameNumber("+34600123456", keys))
        assertTrue(Parsing.sameNumber("0034 600-123-456", keys))
        assertFalse(Parsing.sameNumber("+34600123457", keys))
        assertFalse(Parsing.sameNumber("VODAFONE", keys))
        assertFalse(Parsing.sameNumber("1234", setOf("1234"))) // short codes never match by accident
    }

    @Test fun packageNamesAndLikeEscaping() {
        assertEquals(true, app.freeraven.shell.ShellCommands.isPackageName("com.spotify.music"))
        assertEquals(false, app.freeraven.shell.ShellCommands.isPackageName("Dr.Web"))
        assertEquals(false, app.freeraven.shell.ShellCommands.isPackageName("Google Maps"))
        assertEquals("50\\% off\\_now", app.freeraven.capabilities.tools.likeEscape("50% off_now"))
    }
}
