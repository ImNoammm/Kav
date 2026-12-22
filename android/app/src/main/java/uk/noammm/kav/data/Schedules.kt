package uk.noammm.kav.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.time.LocalDate
import java.time.ZoneId

// Whose week the timetable on the phone is, and where its times count from.
object Schedules {
    private val israel = ZoneId.of("Asia/Jerusalem")

    // Kav's week until the settings are read.
    var source by mutableStateOf(Source.KAV)

    fun today(): LocalDate = LocalDate.now(israel)
    // Where a day's timetable seconds count from, in epoch seconds: noon less twelve hours. That's its midnight, but
    // for the two days a year the clocks change, when it keeps the rest of the day's times the clock's own.
    fun base(day: LocalDate): Long = day.atTime(12, 0).atZone(israel).toEpochSecond() - 43_200
}
