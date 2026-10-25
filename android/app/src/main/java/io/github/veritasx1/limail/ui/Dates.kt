package io.github.veritasx1.limail.ui

import io.github.veritasx1.limail.i18n.I18n
import io.github.veritasx1.limail.i18n.tr
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/** Dates in the list like Apple Mail: today the time, yesterday "Gestern", this week the weekday, else the date. */
object Dates {
    private val WEEKDAYS get() = listOf(tr("Montag"), tr("Dienstag"), tr("Mittwoch"), tr("Donnerstag"), tr("Freitag"), tr("Samstag"), tr("Sonntag"))

    fun time(at: ZonedDateTime): String = when (I18n.language()) {
        "en" -> "${(at.hour + 11) % 12 + 1}:%02d %s".format(at.minute, if (at.hour < 12) "AM" else "PM")
        else -> "%02d:%02d".format(at.hour, at.minute)
    }

    fun numeric(day: LocalDate): String = when (I18n.language()) {
        "en" -> "${day.monthValue}/${day.dayOfMonth}/${day.year % 100}"
        "fr" -> "%02d/%02d/%04d".format(day.dayOfMonth, day.monthValue, day.year)
        else -> "%02d.%02d.%02d".format(day.dayOfMonth, day.monthValue, day.year % 100)
    }

    fun list(millis: Long, now: ZonedDateTime = ZonedDateTime.now(), zone: ZoneId = now.zone): String {
        val at = Instant.ofEpochMilli(millis).atZone(zone)
        val days = java.time.temporal.ChronoUnit.DAYS.between(at.toLocalDate(), now.toLocalDate())
        return when {
            days <= 0L -> time(at)
            days == 1L -> tr("Gestern")
            days < 7L -> WEEKDAYS[at.dayOfWeek.value - 1]
            else -> numeric(at.toLocalDate())
        }
    }

    /** "Gerade aktualisiert" / "Aktualisiert um 10:42" – the line at the bottom of the mailboxes. */
    fun updated(millis: Long?, now: Long = System.currentTimeMillis()): String = when {
        millis == null -> ""
        now - millis < 60_000 -> tr("Gerade aktualisiert")
        else -> tr("Aktualisiert um {time}", "time" to time(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault())))
    }

    /** "heute um 21:00", "morgen um 08:00", "am 12.10.26 um 08:00" – for reminders and later sends. */
    fun reminder(millis: Long, now: ZonedDateTime = ZonedDateTime.now()): String {
        val at = Instant.ofEpochMilli(millis).atZone(now.zone)
        val days = java.time.temporal.ChronoUnit.DAYS.between(now.toLocalDate(), at.toLocalDate())
        return when (days) {
            0L -> tr("heute um {time}", "time" to time(at))
            1L -> tr("morgen um {time}", "time" to time(at))
            else -> tr("am {date} um {time}", "date" to numeric(at.toLocalDate()), "time" to time(at))
        }
    }

    /** „Donnerstag, 08.10.26“ – a calendar day said in full (TalkBack in the date sheet). */
    fun dayName(day: LocalDate): String = WEEKDAYS[day.dayOfWeek.value - 1] + ", " + numeric(day)

    /** The weekday's first two letters, Monday first, for the calendar's header row. */
    fun weekdayShort(): List<String> = WEEKDAYS.map { it.take(2) }

    /** The locale of the app's language (month names in the date sheet). */
    fun locale(): java.util.Locale = java.util.Locale.forLanguageTag(I18n.language())

    /** Apple's quick choices: in an hour, tonight at 21:00 (until 20:00), tomorrow at 8:00. */
    fun quickTimes(now: ZonedDateTime = ZonedDateTime.now()): List<Pair<String, Long>> = listOfNotNull(
        tr("In 1 Stunde") to now.plusHours(1).toInstant().toEpochMilli(),
        if (now.hour < 20) tr("Heute Abend") to now.withHour(21).withMinute(0).withSecond(0).toInstant().toEpochMilli() else null,
        tr("Morgen") to now.plusDays(1).withHour(8).withMinute(0).withSecond(0).toInstant().toEpochMilli(),
    )
}
