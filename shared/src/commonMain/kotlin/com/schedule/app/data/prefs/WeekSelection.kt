package com.schedule.app.data.prefs

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

// ─── Выбранная неделя на экране файлов ───────────────────────────────────────
// null — обычный вид («сегодня и дальше», как было всегда); число — смещение
// выбранной недели от текущей (0 — эта, −1 — прошлая, +1 — следующая) и тогда
// список показывает дни именно этой недели.
//
// Намеренно НЕ сохраняется между запусками: приложение каждый раз открывается
// на сегодняшнем дне, а не на неделе, которую смотрели в прошлый раз. Сбрасывается
// и при смене колледжа (см. AppPrefs.setCollege) — у колледжей разные наборы недель.

object WeekSelection {
    private val _offset = MutableStateFlow<Int?>(null)
    val offset: StateFlow<Int?> = _offset.asStateFlow()

    fun select(offset: Int?) { _offset.value = offset }

    fun reset() { _offset.value = null }
}
