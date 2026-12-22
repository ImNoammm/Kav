package uk.noammm.kav.data

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

internal object SavedTripReminderTimes {
    val zone: ZoneId = ZoneId.of("Asia/Jerusalem")
    fun date(epoch: Long): LocalDate = Instant.ofEpochSecond(epoch).atZone(zone).toLocalDate()
    fun time(epoch: Long): LocalTime = Instant.ofEpochSecond(epoch).atZone(zone).toLocalTime().withSecond(0).withNano(0)
    fun on(date: LocalDate, time: LocalTime): Long = date.atTime(time).atZone(zone).toEpochSecond()
    // The days a reminder repeats on, as Line alerts keep theirs: bit 0 is Sunday, bit 6 Saturday. Sunday to Thursday
    // is the default, and what a reminder saved before the days could be chosen repeats on.
    const val WEEKDAYS = 0b0011111
    // Sunday to Thursday, Friday and Saturday have timetables of their own, the night's rides the day before's.
    fun dayKind(epoch: Long): Int = maxOf(date(epoch - 4 * 3600).dayOfWeek.value % 7, 4)
    fun repeatsOn(date: LocalDate, days: Int): Boolean = days and (1 shl (date.dayOfWeek.value % 7)) != 0
    // The next of the chosen days, at the kept departure's time of day, whose reminder is still to come. Days must hold
    // at least one day.
    fun nextWeekday(anchor: Long, after: Long, minutes: Int, now: Long, days: Int): Long {
        val first = if (after == 0L) date(anchor) else date(after).plusDays(1)
        return generateSequence(maxOf(first, date(now))) { it.plusDays(1) }.filter { repeatsOn(it, days) }.map {
            on(it, time(anchor))
        }.first { canSet(it, minutes, now) }
    }
    fun matches(planned: Long, anchor: Long): Boolean = planned > 0 && planned / 60 == anchor / 60
    // How far a kept departure can move and still be the rider's: past this it is rarely told from the bus beside it.
    const val MOVED_MOST = 10
    // The planned times at the stops along a line are worked out again every night from its past trips, so a bus nobody
    // moved is a minute or two off from day to day: that is the kept departure, not a moved one.
    const val RETIMED_MOST = 2
    fun apart(a: Long, b: Long): Int = kotlin.math.abs(a / 60 - b / 60).toInt()
    // The kept departure among all its line's that day around its time: the nearest, when every other is at least twice
    // as far. On a line every 5 minutes with no 7:42, the 7:40 and the 7:45 are as likely buses of their own; every half
    // hour, the 7:45 is the 7:42 moved.
    fun sameDeparture(kept: Long, departures: Collection<Long>): Long? {
        val near = departures.distinctBy { it / 60 }.sortedBy { apart(it, kept) }
        val first = near.firstOrNull() ?: return null
        val off = apart(first, kept)
        return first.takeIf { off <= MOVED_MOST && date(it) == date(kept) && (near.size < 2 || apart(near[1], kept) >= 2 * off) }
    }
    fun minuteOfDay(epoch: Long): Int = time(epoch).toSecondOfDay() / 60
    // Where a search of another date starts: the kept trip's own time of day on that date, as a repeating reminder looks
    // for its next departure (nextWeekday), and never in the past. From midnight the planner answers the night's first
    // rides, which a daytime trip is never among.
    fun searchFrom(date: LocalDate, trip: Long, now: Long): Long = maxOf(on(date, time(trip)), now + 60)
    fun at(departure: Long, minutes: Int): Long = departure - minutes * 60L
    fun canSet(departure: Long, minutes: Int, now: Long): Boolean = minutes in 1..1440 && at(departure, minutes) > now
    // The picker's one candidate a reminder can actually be set for becomes the chosen departure on its own;
    // zero or several settable ones stay the rider's to pick. A listed departure whose reminder time has already
    // passed for the active offset is not settable and never auto-picked.
    fun autoPick(choices: List<Long>, minutes: Int, now: Long): Long? = choices.filter { canSet(it, minutes, now) }.singleOrNull()
    fun due(departure: Long, minutes: Int, now: Long): Boolean = now >= at(departure, minutes) && now < departure
    // Whether a saved trip's reminder is on, as its bell shows it: one with a departure to come, and one repeating on
    // its days also between its departures, while the next one is still to be found.
    fun on(next: Long, repeat: Boolean): Boolean = next > 0 || repeat
}
