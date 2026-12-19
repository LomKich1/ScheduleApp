package com.schedule.app.data.model

// ─── Таблица звонков колледжа ────────────────────────────────────────────────
// То, что показывает BellsScreen. Для СаМеК строится из локального справочника
// [Bells], для остальных колледжей — из времён, которые отдаёт сайт (см.
// BellsRepository). Дни с одинаковым временем объединяются в один вариант
// («Пн–Пт», «Сб»), поэтому число вкладок на экране зависит от колледжа.

/**
 * Одна пара. [start2]/[end2] — вторая половина пары после перемены внутри неё
 * (у СаМеК пара = 2 × 45 мин); у остальных колледжей пара цельная, и они null.
 */
data class BellSlot(
    val roman: String,
    val start1: String,
    val end1: String,
    val start2: String? = null,
    val end2: String? = null,
) {
    val totalStart: String get() = start1
    val totalEnd: String get() = end2 ?: end1
    val hasBreak: Boolean get() = start2 != null
    val durationMin: Int get() = bellMinutes(totalEnd) - bellMinutes(totalStart)
    val breakMin: Int? get() = if (start2 != null) bellMinutes(start2) - bellMinutes(end1) else null
}

/** Набор пар, действующий в [days] (ISO-8601: понедельник = 1 … воскресенье = 7). */
data class BellVariant(
    val label: String,
    val days: Set<Int>,
    val slots: List<BellSlot>,
)

data class BellsTable(
    val variants: List<BellVariant>,
    /** true — время получено с сайта колледжа, false — встроенное в приложение. */
    val synced: Boolean = false,
) {
    init { require(variants.isNotEmpty()) { "BellsTable: нужен хотя бы один вариант" } }

    /** Вариант на [isoDay]; для дня без своего варианта (воскресенье) — самый «обычный». */
    fun variantFor(isoDay: Int): BellVariant =
        variants.firstOrNull { isoDay in it.days }
            ?: variants.maxByOrNull { it.days.size }
            ?: variants.first()

    // ── Хранение (чтобы при отсутствии сети показывать последние известные звонки) ──

    fun encode(): String = variants.joinToString("\n") { v ->
        listOf(
            v.label,
            v.days.sorted().joinToString(","),
            v.slots.joinToString(";") { s ->
                listOf(s.roman, s.start1, s.end1, s.start2.orEmpty(), s.end2.orEmpty()).joinToString(",")
            },
        ).joinToString("\t")
    }

    companion object {
        private val DAY_SHORT = listOf("Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Вс")
        private val ROMAN = listOf("I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX", "X")

        fun decode(text: String, synced: Boolean): BellsTable? = runCatching {
            val variants = text.lines().filter { it.isNotBlank() }.map { line ->
                val p = line.split('\t')
                BellVariant(
                    label = p[0],
                    days = p[1].split(',').map { it.toInt() }.toSet(),
                    slots = p[2].split(';').map { s ->
                        val f = s.split(',')
                        BellSlot(f[0], f[1], f[2], f[3].ifEmpty { null }, f[4].ifEmpty { null })
                    },
                )
            }
            BellsTable(variants, synced)
        }.getOrNull()

        /**
         * Встроенные звонки СаМеК, единый источник — [Bells]. Пара показывается целиком
         * («с … до …»), без деления на 45 + перемена + 45 — как и у остальных колледжей.
         */
        fun camek(): BellsTable {
            fun List<BellPeriod>.toSlots() = map { BellSlot(it.num, it.start, it.breakEnd ?: it.end) }
            return BellsTable(
                listOf(
                    BellVariant("Пн", setOf(1), Bells.MON.toSlots()),
                    BellVariant("Вт–Сб", setOf(2, 3, 4, 5, 6), Bells.TUE_SAT.toSlots()),
                ),
                synced = false,
            )
        }

        /** Одно время на все дни Пн–Сб — запасной вариант, пока сайт не ответил. */
        fun uniform(slots: Map<Int, Pair<String, String>>): BellsTable =
            BellsTable(
                listOf(
                    BellVariant(
                        label = "Пн–Сб",
                        days = setOf(1, 2, 3, 4, 5, 6),
                        slots = slots.entries.sortedBy { it.key }.map { (n, t) -> BellSlot(roman(n), t.first, t.second) },
                    )
                ),
                synced = false,
            )

        /**
         * Строит таблицу из времён, увиденных на сайте.
         *
         * [observed]: день недели (ISO) → номер пары → (начало, конец).
         * Если для какого-то дня не увидели некоторую пару, берём её время с другого
         * дня, а если и там нет — из [fallback] (номер пары → время).
         * Возвращает null, если с сайта не пришло ничего.
         */
        fun fromObserved(
            observed: Map<Int, Map<Int, Pair<String, String>>>,
            fallback: Map<Int, Pair<String, String>>,
        ): BellsTable? {
            val days = observed.filterValues { it.isNotEmpty() }
            if (days.isEmpty()) return null

            val nums = (days.values.flatMap { it.keys } + fallback.keys).toSet().sorted()
            val perDay: Map<Int, List<BellSlot>> = days.keys.sorted().associateWith { day ->
                nums.mapNotNull { n ->
                    val t = days[day]?.get(n)
                        ?: days.values.firstNotNullOfOrNull { it[n] }
                        ?: fallback[n]
                    t?.let { BellSlot(roman(n), it.first, it.second) }
                }
            }

            val variants = perDay.entries
                .groupBy({ it.value }, { it.key })
                .map { (slots, ds) -> BellVariant(daysLabel(ds.sorted()), ds.toSet(), slots) }
                .sortedBy { it.days.min() }
            return BellsTable(variants, synced = true)
        }

        private fun roman(n: Int): String = ROMAN.getOrNull(n - 1) ?: n.toString()

        private fun daysLabel(sorted: List<Int>): String {
            fun name(d: Int) = DAY_SHORT.getOrElse(d - 1) { d.toString() }
            val consecutive = sorted.zipWithNext().all { (a, b) -> b == a + 1 }
            return when {
                sorted.size == 1 -> name(sorted.first())
                consecutive -> "${name(sorted.first())}–${name(sorted.last())}"
                else -> sorted.joinToString(", ") { name(it) }
            }
        }
    }
}

/** «08:30» → 510. Мусор считается нулём, чтобы экран не падал на кривом ответе сайта. */
fun bellMinutes(t: String): Int {
    val parts = t.split(':')
    return (parts.getOrNull(0)?.toIntOrNull() ?: 0) * 60 + (parts.getOrNull(1)?.toIntOrNull() ?: 0)
}
