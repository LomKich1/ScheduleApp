package com.schedule.app.data.model

/**
 * Одна строка меню недель.
 * [offset] — смещение от текущей недели (0 — эта, −1 — прошлая, +1 — следующая).
 */
data class WeekOption(
    val offset: Int,
    val title: String,   // «Эта неделя», «Прошлая неделя», «Через 2 недели»
    val range: String,   // «14–20 дек»
)
