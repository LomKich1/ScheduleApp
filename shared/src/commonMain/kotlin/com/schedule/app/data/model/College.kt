package com.schedule.app.data.model

// ─── Источник расписания (колледж) ───────────────────────────────────────────
// Выбирается в меню, которое вырастает из иконки колледжа в шапке главного
// экрана (см. ui/components/CollegeSwitcher.kt).

enum class College(val title: String, val subtitle: String) {
    /** Прежний источник: .doc-файлы на Я.Диске. */
    CAMEK("Основной колледж", "Расписание с Яндекс.Диска"),

    /** СГЭУ, портал БРСО (brso.sseu.ru): публичный JSON API. */
    SSEU("СГЭУ", "Портал БРСО · brso.sseu.ru"),
}
