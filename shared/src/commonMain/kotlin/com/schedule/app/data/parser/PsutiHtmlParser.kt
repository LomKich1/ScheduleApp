package com.schedule.app.data.parser

// ─── Разбор страниц lk.ks.psuti.ru (Колледж связи ПГУТИ) ─────────────────────
// У сайта нет API — только HTML-страницы, поэтому тут чистый разбор текста, без
// сети и без зависимостей (проверяется на сохранённых страницах).
//
//   ?mn=2                  список групп
//   ?mn=2&obj=ID[&wk=N]    расписание группы на неделю
//   ?mn=3                  список преподавателей
//   ?mn=3&obj=ID[&wk=N]    расписание преподавателя на неделю
//
// Страница недели без wk — текущая неделя сайта; в ней же лежат ссылки на
// соседние недели (wk=N−1 / wk=N+1), по ним мы узнаём номер текущей.

object PsutiHtmlParser {

    data class Entry(val id: Long, val name: String)

    /** Шапка страницы недели. [monday] — "2026-12-14"; wk — номера соседних недель. */
    data class WeekInfo(val monday: String?, val prevWk: Int?, val nextWk: Int?)

    /**
     * Пара из расписания группы. Замена «X на: Y» приходит уже как Y ([note] = «замена»);
     * замена на «Свободное время» — это [isFree] (пара отменена).
     */
    data class GroupLesson(
        val date: String,        // "2026-12-14"
        /** Номер пары; 0 — в колонке стоит слово (см. [label]), номер надо вывести по времени. */
        val num: Int,
        /** Слово вместо номера: «Экзамен», «Консультация» и т.п.; "" у обычной пары. */
        val label: String,
        val timeStart: String,   // "09:40"; "" если на странице времени нет
        val timeEnd: String,     // "11:10"; "" у «начало в 09:40» (экзамены) — конец неизвестен
        val method: String,      // "Дистанционно" или ""
        val subject: String,     // "" если [isFree]
        val teacher: String,     // ФИО целиком, "" если нет
        val building: String,    // "Московское шоссе, 120"
        val room: String,        // "250"
        val isFree: Boolean,
        val note: String,        // "замена", "перенос с 18.12.26" или ""
    )

    /** Пара из расписания преподавателя. */
    data class TeacherLesson(
        val date: String,
        val num: Int,
        val timeStart: String,
        val timeEnd: String,
        val subject: String,
        val group: String,       // "ЭИС-1" (может быть список через запятую)
        val building: String,
        val room: String,
        val note: String,
    )

    data class TeacherWeek(
        val lessons: List<TeacherLesson>,
        /** Сетка звонков со страницы: день недели (ISO 1..7) → номер пары → (начало, конец). */
        val grid: Map<Int, Map<Int, Pair<String, String>>>,
    )

    private val DAY_NAMES = listOf("Понедельник", "Вторник", "Среда", "Четверг", "Пятница", "Суббота", "Воскресенье")
    private const val DAY_ALT = "Понедельник|Вторник|Среда|Четверг|Пятница|Суббота|Воскресенье"
    private val OPT = setOf(RegexOption.DOT_MATCHES_ALL)

    private val RE_TIME = Regex("""(\d{1,2}:\d{2})\s*[–—-]\s*(\d{1,2}:\d{2})""")
    private val RE_TIME_ONE = Regex("""\d{1,2}:\d{2}""")
    private val RE_NUM_LABEL = Regex("""^(\d+)?\s*(.*)$""", RegexOption.DOT_MATCHES_ALL)
    private val RE_RANGE = Regex("""с (\d{2})\.(\d{2})\.(\d{4}) по \d{2}\.\d{2}\.\d{4}""")
    private val RE_PREV = Regex("""wk=(\d+)['"]\s*>\s*<h3>\s*предыдущая неделя""")
    private val RE_NEXT = Regex("""wk=(\d+)['"]\s*>\s*<h3>\s*следующая неделя""")
    private val RE_CELL = Regex("""<td[^>]*>(.*?)</td>""", OPT)
    private val RE_TRANSFER = Regex("""перенос с (\d{2}\.\d{2}\.\d{2,4})""", RegexOption.IGNORE_CASE)
    private val RE_REPLACE_SPLIT = Regex("""на:\s*</a>""")
    private val RE_GROUP_IN_PARENS = Regex("""\(([^()]*)\)\s*$""")

    // ── Списки ──────────────────────────────────────────────────────────────

    fun parseGroups(html: String): List<Entry> = parseList(html, mn = 2)

    fun parseTeachers(html: String): List<Entry> = parseList(html, mn = 3)

    private fun parseList(html: String, mn: Int): List<Entry> {
        val re = Regex("""<a[^>]*href=['"]\?mn=$mn&(?:amp;)?obj=(\d+)['"][^>]*>(.*?)</a>""", OPT)
        return re.findAll(html)
            .mapNotNull { m ->
                val name = text(m.groupValues[2]).replace('\n', ' ').trim()
                val id = m.groupValues[1].toLongOrNull()
                if (id == null || name.isEmpty()) null else Entry(id, name)
            }
            .distinctBy { it.id }
            .toList()
    }

    // ── Неделя ──────────────────────────────────────────────────────────────

    fun parseWeek(html: String): WeekInfo {
        val monday = RE_RANGE.find(html)?.let { "${it.groupValues[3]}-${it.groupValues[2]}-${it.groupValues[1]}" }
        return WeekInfo(
            monday = monday,
            prevWk = RE_PREV.find(html)?.groupValues?.get(1)?.toIntOrNull(),
            nextWk = RE_NEXT.find(html)?.groupValues?.get(1)?.toIntOrNull(),
        )
    }

    // ── Расписание группы ───────────────────────────────────────────────────

    fun parseGroupWeek(html: String): List<GroupLesson> {
        val headers = Regex("""<h3>\s*($DAY_ALT)\s+(\d{2})\.(\d{2})\.(\d{4})[^<]*</h3>""").findAll(html).toList()
        if (headers.isEmpty()) return emptyList()

        val result = mutableListOf<GroupLesson>()
        for ((i, h) in headers.withIndex()) {
            val date = "${h.groupValues[4]}-${h.groupValues[3]}-${h.groupValues[2]}"
            val end = headers.getOrNull(i + 1)?.range?.first ?: html.length
            val segment = html.substring(h.range.last + 1, end)

            for (row in Regex("""<tr align=['"]center['"]>(.*?)</tr>""", OPT).findAll(segment)) {
                val cells = RE_CELL.findAll(row.groupValues[1]).map { it.groupValues[1] }.toList()
                if (cells.size < 4) continue

                // Первая колонка — обычно номер пары, но бывает слово: «Экзамен»,
                // «Консультация»… Строку-заголовок («№ пары») отсеиваем по знаку «№».
                val rawNum = text(cells[0]).replace('\n', ' ').trim()
                if (rawNum.contains('№')) continue
                val numMatch = RE_NUM_LABEL.find(rawNum)
                val num = numMatch?.groupValues?.get(1)?.toIntOrNull() ?: 0
                val label = numMatch?.groupValues?.get(2).orEmpty()
                    .trim().trim('.', ',', ':', '-', '–', '(', ')').trim()

                // Время — «09:40 – 11:10» или, у экзаменов, «начало в 09:40» (без конца).
                val timeCell = text(cells[1])
                val time = RE_TIME.find(timeCell)
                val start = time?.groupValues?.get(1) ?: RE_TIME_ONE.find(timeCell)?.value ?: ""
                val end = time?.groupValues?.get(2) ?: ""

                // Пустая дисциплина — это не пара (служебная строка), а не «пара без названия».
                if (text(cells[3]).isEmpty()) continue
                val transfer = RE_TRANSFER.find(timeCell)?.let { "перенос с ${it.groupValues[1]}" }
                val method = text(cells[2]).trim()

                val raw = cells[3]
                val isReplacement = raw.contains("Замена")
                // «Замена X на: Y» — нужна только правая часть, Y.
                val payload = if (isReplacement) raw.split(RE_REPLACE_SPLIT, limit = 2).getOrElse(1) { raw } else raw

                val (head, tail) = splitFont(payload)
                val headLines = lines(head)
                val tailLines = lines(tail)

                val free = headLines.firstOrNull()?.equals("Свободное время", ignoreCase = true) == true
                val roomLine = tailLines.firstOrNull { it.startsWith("Кабинет", ignoreCase = true) }

                result += GroupLesson(
                    date = date,
                    num = num,
                    label = label,
                    timeStart = if (start.isEmpty()) "" else pad(start),
                    timeEnd = if (end.isEmpty()) "" else pad(end),
                    method = method,
                    subject = if (free) "" else headLines.getOrElse(0) { "" },
                    teacher = if (free) "" else headLines.getOrElse(1) { "" },
                    building = tailLines.firstOrNull { it != roomLine }.orEmpty(),
                    room = roomLine?.substringAfter(':')?.trim().orEmpty(),
                    isFree = free,
                    note = transfer ?: if (isReplacement) "замена" else "",
                )
            }
        }
        return result
    }

    // ── Расписание преподавателя ────────────────────────────────────────────

    fun parseTeacherWeek(html: String): TeacherWeek {
        val anchors = Regex("""<a name=['"](\d{4})(\d{2})(\d{2})['"][^>]*>\s*<b>($DAY_ALT)</b>""").findAll(html).toList()
        val lessons = mutableListOf<TeacherLesson>()
        val grid = mutableMapOf<Int, MutableMap<Int, Pair<String, String>>>()

        for ((i, a) in anchors.withIndex()) {
            val date = "${a.groupValues[1]}-${a.groupValues[2]}-${a.groupValues[3]}"
            val isoDay = DAY_NAMES.indexOf(a.groupValues[4]) + 1
            val end = anchors.getOrNull(i + 1)?.range?.first ?: html.length
            val segment = html.substring(a.range.last + 1, end)

            for (row in Regex("""<tr><td height=['"]50['"].*?</tr>""", OPT).findAll(segment)) {
                val cells = RE_CELL.findAll(row.value).map { it.groupValues[1] }.toList()
                if (cells.size < 3) continue
                val num = text(cells[0]).toIntOrNull() ?: continue
                val time = RE_TIME.find(text(cells[1])) ?: continue
                val start = pad(time.groupValues[1])
                val endT = pad(time.groupValues[2])
                grid.getOrPut(isoDay) { mutableMapOf() }[num] = start to endT

                val raw = cells[2]
                if (text(raw).isEmpty()) continue
                val room = cells.getOrNull(3)?.let { text(it) }.orEmpty()
                val isReplacement = raw.contains("Замена")
                val payload = if (isReplacement) raw.split(RE_REPLACE_SPLIT, limit = 2).getOrElse(1) { raw } else raw

                for (item in splitTeacherItems(payload)) {
                    if (item.subject.equals("Свободное время", ignoreCase = true)) continue
                    lessons += TeacherLesson(
                        date = date, num = num, timeStart = start, timeEnd = endT,
                        subject = item.subject, group = item.group, building = item.building,
                        room = room, note = if (isReplacement) "замена" else "",
                    )
                }
            }
        }
        return TeacherWeek(lessons, grid)
    }

    private class TeacherItem(val subject: String, val group: String, val building: String)

    /** В одной ячейке может быть несколько пар подряд: `<b>Предмет</b><br>Фамилия(ГРУППА)<font>…</font>`. */
    private fun splitTeacherItems(html: String): List<TeacherItem> {
        val bold = Regex("""<b>(.*?)</b>(.*?)(?=<b>|$)""", OPT).findAll(html).toList()
        if (bold.isEmpty()) {
            val (head, tail) = splitFont(html)
            val l = lines(head)
            val subject = l.firstOrNull() ?: return emptyList()
            return listOf(TeacherItem(subject, groupOf(l.getOrNull(1)), lines(tail).firstOrNull().orEmpty()))
        }
        return bold.mapNotNull { m ->
            val subject = text(m.groupValues[1]).replace('\n', ' ').trim()
            if (subject.isEmpty()) return@mapNotNull null
            val (head, tail) = splitFont(m.groupValues[2])
            TeacherItem(subject, groupOf(lines(head).firstOrNull()), lines(tail).firstOrNull().orEmpty())
        }
    }

    /** «Солодовников П.П.(ЭИС-1)» → «ЭИС-1». */
    private fun groupOf(line: String?): String =
        line?.let { RE_GROUP_IN_PARENS.find(it)?.groupValues?.get(1)?.trim() }.orEmpty()

    // ── Утилиты ─────────────────────────────────────────────────────────────

    /** Делит ячейку на часть до `<font …>` (предмет/преподаватель) и содержимое `<font>` (корпус/кабинет). */
    private fun splitFont(html: String): Pair<String, String> {
        val i = html.indexOf("<font", ignoreCase = true)
        return if (i < 0) html to "" else html.substring(0, i) to html.substring(i)
    }

    /** Непустые строки текста, где `<br>` — перенос. */
    private fun lines(html: String): List<String> =
        text(html).lines().map { it.trim() }.filter { it.isNotEmpty() }

    /** HTML → текст: `<br>` в перенос строки, теги вон, сущности в символы. */
    fun text(html: String): String {
        val noBr = html.replace(Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE), "\n")
        val noTags = noBr.replace(Regex("""<[^>]*>"""), "")
        return noTags
            .replace("&nbsp;", " ").replace("&amp;", "&").replace("&quot;", "\"")
            .replace("&lt;", "<").replace("&gt;", ">").replace("&#39;", "'")
            .replace('\u00A0', ' ')
            .lines().joinToString("\n") { it.trim() }
            .trim()
    }

    private fun pad(t: String): String = if (t.length == 4) "0$t" else t
}
