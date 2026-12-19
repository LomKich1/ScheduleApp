package com.schedule.app.data.model

// ─── Источник расписания (колледж) ───────────────────────────────────────────
// Выбирается в меню, которое вырастает из иконки колледжа в шапке главного
// экрана (см. ui/components/CollegeSwitcher.kt).

enum class College(val title: String, val subtitle: String) {
    /** Прежний источник: .doc-файлы на Я.Диске. */
    CAMEK("СаМеК", "Расписание с Яндекс.Диска"),

    /** СГЭУ, портал БРСО (brso.sseu.ru): публичный JSON API. */
    SSEU("СГЭУ", "Портал БРСО · brso.sseu.ru"),

    /** ПГУТИ, Колледж связи (lk.ks.psuti.ru): сайт без API, расписание разбирается из HTML. */
    PSUTI("ПГУТИ", "Колледж связи · lk.ks.psuti.ru"),
}
