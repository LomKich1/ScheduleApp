package com.schedule.app.util

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil
import kotlinx.datetime.minus
import kotlinx.datetime.plus

// ─── Недели для меню выбора недели ────────────────────────────────────────────
// Неделя задаётся СМЕЩЕНИЕМ от текущей: 0 — эта, −1 — прошлая, +1 — следующая.
// Неделя идёт с понедельника по воскресенье (диапазон в подписях — по ней же).

private val MONTHS_SHORT = listOf(
    "янв", "фев", "мар", "апр", "мая", "июн", "июл", "авг", "сен", "окт", "ноя", "дек",
)

/** Понедельник недели, в которую попадает [date]. */
fun weekMondayOf(date: LocalDate): LocalDate =
    date.minus(date.dayOfWeek.ordinal, DateTimeUnit.DAY)

/** Понедельник недели со смещением [offset] от текущей. */
fun weekMonday(offset: Int): LocalDate =
    weekMondayOf(currentLocalDateTime().date).plus(7 * offset, DateTimeUnit.DAY)

/** На сколько недель неделя, в которую попадает [date], отстоит от текущей. */
fun weekOffsetOf(date: LocalDate): Int =
    weekMondayOf(currentLocalDateTime().date).daysUntil(weekMondayOf(date)) / 7

/** «14–20 дек» или, если неделя на стыке месяцев, «28 дек – 3 янв». */
fun weekRangeLabel(offset: Int): String {
    val mon = weekMonday(offset)
    val sun = mon.plus(6, DateTimeUnit.DAY)
    val monMonth = MONTHS_SHORT[mon.monthNumber - 1]
    val sunMonth = MONTHS_SHORT[sun.monthNumber - 1]
    return if (mon.monthNumber == sun.monthNumber) "${mon.dayOfMonth}–${sun.dayOfMonth} $sunMonth"
    else "${mon.dayOfMonth} $monMonth – ${sun.dayOfMonth} $sunMonth"
}

/** «Эта неделя», «Прошлая неделя», «Через 2 недели», «3 недели назад»… */
fun weekTitle(offset: Int): String = when {
    offset == 0  -> "Эта неделя"
    offset == 1  -> "Следующая неделя"
    offset == -1 -> "Прошлая неделя"
    offset > 0   -> "Через ${weeksWordAccusative(offset)}"
    else         -> "${weeksWordNominative(-offset)} назад"
}

private fun weeksWordNominative(n: Int): String = "$n " + when {
    n % 100 in 11..14 -> "недель"
    n % 10 == 1       -> "неделя"
    n % 10 in 2..4    -> "недели"
    else              -> "недель"
}

private fun weeksWordAccusative(n: Int): String = "$n " + when {
    n % 100 in 11..14 -> "недель"
    n % 10 == 1       -> "неделю"
    n % 10 in 2..4    -> "недели"
    else              -> "недель"
}
