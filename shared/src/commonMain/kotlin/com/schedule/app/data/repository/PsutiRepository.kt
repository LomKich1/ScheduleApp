package com.schedule.app.data.repository

import com.schedule.app.data.model.LessonEntry
import com.schedule.app.data.model.ScheduleDay
import com.schedule.app.data.model.ScheduleFile
import com.schedule.app.data.model.ScheduleParseResult
import com.schedule.app.data.model.TeacherDay
import com.schedule.app.data.model.TeacherLessonEntry
import com.schedule.app.data.model.TeacherParseResult
import com.schedule.app.data.parser.PsutiHtmlParser
import com.schedule.app.data.remote.PsutiApi
import com.schedule.app.util.Logger
import com.schedule.app.util.currentLocalDateTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.datetime.Clock
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil
import kotlinx.datetime.minus
import kotlinx.datetime.plus

// ─── PsutiRepository (Колледж связи ПГУТИ, lk.ks.psuti.ru) ───────────────────
// Устроен так же, как BrsoRepository: «файлы» — это ДНЫ, список дней считается по
// календарю без сети, а в сеть ходим только за списком групп/преподавателей
// (кеш на LIST_TTL_MS) и за неделей выбранной группы/преподавателя (кеш на
// SCHEDULE_TTL_MS: переключение дней внутри недели идёт из кеша).
//
// Отличие от БРСО: сайт отдаёт одну неделю на страницу, а не окно из двух, и
// номер недели (wk) нужно знать заранее. Его берём от текущей недели сайта: на
// странице без wk есть ссылки «предыдущая» (wk−1) и «следующая» (wk+1), а
// нумерация идёт подряд.
//
// Файл-день: downloadUrl = "psuti:2026-12-18".

object PsutiRepository {

    private const val TAG = "PsutiRepo"
    const val URL_PREFIX = "psuti:"

    private const val LIST_TTL_MS = 6 * 60 * 60 * 1000L
    private const val SCHEDULE_TTL_MS = 5 * 60 * 1000L

    private val DAY_NAMES = listOf(
        "Понедельник", "Вторник", "Среда", "Четверг", "Пятница", "Суббота", "Воскресенье",
    )
    private val ROMAN = listOf("I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX", "X")

    /** Время пар в будни и в субботу (запасной вариант и время для «окон»). */
    val SLOTS_WEEKDAY: Map<Int, Pair<String, String>> = mapOf(
        1 to ("08:00" to "09:30"), 2 to ("09:40" to "11:10"), 3 to ("11:40" to "13:10"),
        4 to ("13:20" to "14:50"), 5 to ("15:10" to "16:40"), 6 to ("16:50" to "18:20"),
        7 to ("18:30" to "20:00"),
    )
    val SLOTS_SATURDAY: Map<Int, Pair<String, String>> = mapOf(
        1 to ("08:00" to "09:30"), 2 to ("09:40" to "11:10"), 3 to ("11:30" to "13:00"),
        4 to ("13:10" to "14:40"), 5 to ("14:50" to "16:20"), 6 to ("16:30" to "18:00"),
        7 to ("18:10" to "19:40"),
    )

    /** Встроенная сетка в формате «день недели → пара → время» (для звонков без сети). */
    fun defaultBells(): Map<Int, Map<Int, Pair<String, String>>> =
        (1..5).associateWith { SLOTS_WEEKDAY } + (6 to SLOTS_SATURDAY)

    fun isPsutiFile(file: ScheduleFile): Boolean = file.downloadUrl.startsWith(URL_PREFIX)

    // ── Дни (без сети) ──────────────────────────────────────────────────────

    /** Дни с сегодняшнего до субботы следующей недели; воскресенья пропускаем. */
    /**
     * [weekOffset] == null — как всегда: с сегодняшнего дня до субботы следующей
     * недели. Число — выбранная неделя целиком (Пн–Сб; 0 — эта, −1 — прошлая,
     * +1 — следующая): воскресенья не показываем, занятий в них нет.
     */
    fun days(weekOffset: Int? = null): List<ScheduleFile> {
        val today = currentLocalDateTime().date
        if (weekOffset != null) {
            val monday = mondayOf(today).plus(7 * weekOffset, DateTimeUnit.DAY)
            return (0..5).map { fileFor(monday.plus(it, DateTimeUnit.DAY), today) }
        }
        val last = mondayOf(today).plus(13, DateTimeUnit.DAY)
        val result = mutableListOf<ScheduleFile>()
        var d = today
        while (d <= last) {
            if (d.dayOfWeek.ordinal != 6) result += fileFor(d, today)
            d = d.plus(1, DateTimeUnit.DAY)
        }
        return result
    }

    private fun fileFor(date: LocalDate, today: LocalDate): ScheduleFile {
        val dayName = DAY_NAMES[date.dayOfWeek.ordinal]
        val dd = date.dayOfMonth.toString().padStart(2, '0')
        val mm = date.monthNumber.toString().padStart(2, '0')
        return ScheduleFile(
            name = "$dd.$mm.${date.year} ${dayName.uppercase()}",
            dayLabel = dayName,
            dateLabel = "$dd.$mm",
            downloadUrl = "$URL_PREFIX$date",
            isToday = date == today,
        )
    }

    private fun dateOf(file: ScheduleFile): LocalDate =
        LocalDate.parse(file.downloadUrl.removePrefix(URL_PREFIX))

    private fun mondayOf(date: LocalDate): LocalDate =
        date.minus(date.dayOfWeek.ordinal, DateTimeUnit.DAY)

    private fun nowMs(): Long = Clock.System.now().toEpochMilliseconds()

    // ── Списки групп и преподавателей (кеш) ─────────────────────────────────

    private val listMutex = Mutex()
    private var groups: List<PsutiHtmlParser.Entry> = emptyList()
    private var groupsAt = 0L
    private var teachers: List<Pair<String, PsutiHtmlParser.Entry>> = emptyList()   // отображаемое имя → преподаватель
    private var teachersAt = 0L

    private suspend fun ensureGroups(): List<PsutiHtmlParser.Entry> = listMutex.withLock {
        if (groups.isNotEmpty() && nowMs() - groupsAt < LIST_TTL_MS) return@withLock groups
        val html = PsutiApi.groupsPage()
        val parsed = withContext(Dispatchers.Default) { PsutiHtmlParser.parseGroups(html) }
        if (parsed.isEmpty()) throw Exception("ПГУТИ: на странице нет списка групп")
        groups = parsed.distinctBy { it.name }
        groupsAt = nowMs()
        Logger.d(TAG, "группы: ${groups.size}")
        groups
    }

    private suspend fun ensureTeachers(): List<Pair<String, PsutiHtmlParser.Entry>> = listMutex.withLock {
        if (teachers.isNotEmpty() && nowMs() - teachersAt < LIST_TTL_MS) return@withLock teachers
        val html = PsutiApi.teachersPage()
        val parsed = withContext(Dispatchers.Default) { PsutiHtmlParser.parseTeachers(html) }
        if (parsed.isEmpty()) throw Exception("ПГУТИ: на странице нет списка преподавателей")
        val duplicated = parsed.groupingBy { it.name }.eachCount().filterValues { it > 1 }.keys
        teachers = parsed
            .map { t -> (if (t.name in duplicated) "${t.name} (№${t.id})" else t.name) to t }
            .sortedBy { it.first }
        teachersAt = nowMs()
        Logger.d(TAG, "преподаватели: ${teachers.size}")
        teachers
    }

    suspend fun groupNames(): List<String> = ensureGroups().map { it.name }

    suspend fun teacherNames(): List<String> = ensureTeachers().map { it.first }

    // ── Недели (кеш + определение номера недели) ────────────────────────────

    /** Соответствие «понедельник ↔ номер недели wk»; нумерация идёт подряд. */
    private class Base(val monday: LocalDate, val wk: Int)

    private class CachedGroupWeek(val at: Long, val lessons: List<PsutiHtmlParser.GroupLesson>)
    private class CachedTeacherWeek(val at: Long, val week: PsutiHtmlParser.TeacherWeek)

    // Один замок на все запросы недель: сайт маленький, а параллельные запросы
    // ничего не ускоряют, зато делают определение номера недели гонкой.
    private val fetchMutex = Mutex()
    private var base: Base? = null
    private val groupWeeks = mutableMapOf<String, CachedGroupWeek>()
    private val teacherWeeks = mutableMapOf<String, CachedTeacherWeek>()

    private fun weeksBetween(from: LocalDate, to: LocalDate): Int = from.daysUntil(to) / 7

    /** HTML недели с понедельником [target] для группы (mn = 2) или преподавателя (mn = 3). */
    private suspend fun weekHtml(mn: Int, id: Long, target: LocalDate): String {
        base?.let { b ->
            val html = PsutiApi.schedulePage(mn, id, b.wk + weeksBetween(b.monday, target))
            if (PsutiHtmlParser.parseWeek(html).monday == target.toString()) return html
            Logger.w(TAG, "номер недели не сошёлся с датой — определяем заново")
            base = null
        }

        // Страница без wk — текущая неделя сайта; по её ссылкам узнаём номер.
        val first = PsutiApi.schedulePage(mn, id, null)
        val info = PsutiHtmlParser.parseWeek(first)
        val monday = info.monday?.let { LocalDate.parse(it) }
        val wk = info.prevWk?.plus(1) ?: info.nextWk?.minus(1)
        if (monday == null || wk == null) throw Exception("ПГУТИ: не удалось определить неделю на странице")
        base = Base(monday, wk)
        if (monday == target) return first
        return PsutiApi.schedulePage(mn, id, wk + weeksBetween(monday, target))
    }

    private suspend fun groupWeek(id: Long, monday: LocalDate): List<PsutiHtmlParser.GroupLesson> =
        fetchMutex.withLock {
            val key = "$id:$monday"
            groupWeeks[key]?.let {
                if (nowMs() - it.at < SCHEDULE_TTL_MS) {
                    Logger.d(TAG, "группа $key → из кеша")
                    return@withLock it.lessons
                }
            }
            val html = weekHtml(2, id, monday)
            val lessons = withContext(Dispatchers.Default) { PsutiHtmlParser.parseGroupWeek(html) }
            groupWeeks[key] = CachedGroupWeek(nowMs(), lessons)
            lessons
        }

    private suspend fun teacherWeek(id: Long, monday: LocalDate): PsutiHtmlParser.TeacherWeek =
        fetchMutex.withLock {
            val key = "$id:$monday"
            teacherWeeks[key]?.let {
                if (nowMs() - it.at < SCHEDULE_TTL_MS) {
                    Logger.d(TAG, "преподаватель $key → из кеша")
                    return@withLock it.week
                }
            }
            val html = weekHtml(3, id, monday)
            val week = withContext(Dispatchers.Default) { PsutiHtmlParser.parseTeacherWeek(html) }
            teacherWeeks[key] = CachedTeacherWeek(nowMs(), week)
            week
        }

    // ── Группа → день ───────────────────────────────────────────────────────

    /**
     * Пустой день возвращается как Found с пустым списком пар — решать, что
     * показать («пар нет»), должен вызывающий (как и в БРСО).
     */
    suspend fun groupDay(groupName: String, file: ScheduleFile): ScheduleParseResult {
        val group = ensureGroups().firstOrNull { it.name == groupName } ?: return ScheduleParseResult.NotFound
        val date = dateOf(file)
        val isoDay = date.dayOfWeek.ordinal + 1
        val lessons = groupWeek(group.id, mondayOf(date)).filter { it.date == date.toString() }

        // Вместо номера на сайте бывает слово («Экзамен», «Консультация»): номер
        // тогда выводим по времени начала, а слово уйдёт в название пары.
        val placed = lessons.map { l -> l to (if (l.num > 0) l.num else slotFor(isoDay, l.timeStart)) }
        val byNum = placed.filter { it.second != null }.groupBy({ it.second!! }, { it.first })
        val unplaced = placed.filter { it.second == null }.map { it.first }   // ни номера, ни времени

        val entries = mutableListOf<LessonEntry>()
        if (byNum.isNotEmpty()) {
            for (n in byNum.keys.min()..byNum.keys.max()) {
                val atSlot = byNum[n]
                if (atSlot.isNullOrEmpty()) {
                    val (s, e) = slotTime(isoDay, n)
                    entries += windowEntry(n, s, e)
                } else {
                    for (l in atSlot.sortedBy { it.subject }) entries += lessonEntry(l, n, isoDay)
                }
            }
            // Отменённые пары (замена на «Свободное время») по краям дня — не «окна»,
            // а просто начало/конец занятий позже/раньше.
            while (entries.isNotEmpty() && entries.first().isWindow) entries.removeAt(0)
            while (entries.isNotEmpty() && entries.last().isWindow) entries.removeAt(entries.lastIndex)
        }
        // Пары, у которых на странице нет ни номера, ни времени, не теряем — в конец дня.
        for (l in unplaced) entries += lessonEntry(l, 0, isoDay)
        return ScheduleParseResult.Found(
            ScheduleDay(header = "${file.dayLabel} · ${file.dateLabel}", lessons = entries, isToday = file.isToday)
        )
    }

    /** [n] — номер пары (по сайту или выведенный по времени); 0 — определить нечем. */
    private fun lessonEntry(l: PsutiHtmlParser.GroupLesson, n: Int, isoDay: Int): LessonEntry =
        if (l.isFree) {
            windowEntry(n, l.timeStart, l.timeEnd)
        } else {
            val startMin = toMin(l.timeStart)
            // У экзамена конец неизвестен («начало в 09:40») — на экране так и пишем, а для
            // подсветки «сейчас» берём конец ближайшей пары по звонку или +1,5 часа.
            val endMin = if (l.timeEnd.isNotEmpty()) toMin(l.timeEnd)
            else slotEnd(isoDay, l.timeStart)?.let { toMin(it) } ?: (startMin + 90)
            LessonEntry(
                num = roman(n), timeStart = l.timeStart, timeEnd = l.timeEnd,
                breakStart = null, breakEnd = null,
                startMin = startMin, endMin = endMin,
                subject = subjectOf(l.label, l.subject, l.note),
                teacher = shortFio(l.teacher).ifEmpty { null },
                room = roomOf(l.method, l.room, l.building),
                isWindow = false,
            )
        }

    private fun windowEntry(num: Int, start: String, end: String) = LessonEntry(
        num = roman(num), timeStart = start, timeEnd = end, breakStart = null, breakEnd = null,
        startMin = toMin(start), endMin = toMin(end),
        subject = "", teacher = null, room = null, isWindow = true,
    )

    // ── Преподаватель → день ────────────────────────────────────────────────

    suspend fun teacherDay(teacherName: String, file: ScheduleFile): TeacherParseResult {
        val teacher = ensureTeachers().firstOrNull { it.first == teacherName }?.second
            ?: return TeacherParseResult.NotFound
        val date = dateOf(file)
        val lessons = teacherWeek(teacher.id, mondayOf(date)).lessons.filter { it.date == date.toString() }
        if (lessons.isEmpty()) return TeacherParseResult.NotFound

        // Одна и та же пара у нескольких групп (поток) приходит отдельными строками —
        // склеиваем в одну карточку со списком групп.
        val merged = lessons
            .groupBy { listOf(it.num, it.subject, it.building, it.room) }
            .values
            .map { same ->
                val l = same.first()
                TeacherLessonEntry(
                    num = roman(l.num), timeStart = l.timeStart, timeEnd = l.timeEnd,
                    breakStart = null, breakEnd = null,
                    startMin = toMin(l.timeStart), endMin = toMin(l.timeEnd),
                    group = shortList(same.map { it.group }.filter { it.isNotEmpty() }.distinct().sorted(), 3).orEmpty(),
                    subject = subjectOf("", l.subject, l.note),
                    room = roomOf("", l.room, l.building),
                )
            }
            .sortedWith(compareBy({ it.startMin }, { it.subject }))

        return TeacherParseResult.Found(
            TeacherDay(header = "${file.dayLabel} · ${file.dateLabel}", lessons = merged, isToday = file.isToday)
        )
    }

    // ── Звонки ──────────────────────────────────────────────────────────────
    // Страница любого преподавателя содержит полную сетку времён на всю неделю
    // (все 7 слотов каждого дня, даже пустые) — одного запроса достаточно.

    /** День недели (ISO, 1..7) → номер пары → (начало, конец). */
    suspend fun observedBells(): Map<Int, Map<Int, Pair<String, String>>> {
        val anyTeacher = ensureTeachers().firstOrNull()?.second ?: return emptyMap()
        val week = teacherWeek(anyTeacher.id, mondayOf(currentLocalDateTime().date))
        if (week.grid.isEmpty()) throw Exception("ПГУТИ: на странице нет сетки звонков")
        Logger.d(TAG, "звонки: дней ${week.grid.size}")
        return week.grid
    }

    // ── Утилиты ─────────────────────────────────────────────────────────────

    fun clearCache() {
        Logger.d(TAG, "clearCache()")
        groups = emptyList(); groupsAt = 0L
        teachers = emptyList(); teachersAt = 0L
        groupWeeks.clear()
        teacherWeeks.clear()
        // base не сбрасываем: связь «понедельник ↔ wk» от обновления не меняется.
    }

    /** «Экзамен: Теория электрических цепей (замена)». */
    private fun subjectOf(label: String, subject: String, note: String): String {
        val base = if (label.isBlank()) subject else "$label: $subject"
        return if (note.isBlank()) base else "$base ($note)"
    }

    /** «Лизунова Екатерина Александровна» → «Лизунова Е.А.». */
    private fun shortFio(full: String): String {
        val parts = full.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (parts.size < 2) return full.trim()
        val initials = parts.drop(1).joinToString("") { "${it.first().uppercaseChar()}." }
        return "${parts[0]} $initials"
    }

    /** «каб. 250 · Московское шоссе, 120»; у дистанционной пары — просто «дистанционно». */
    private fun roomOf(method: String, room: String, building: String): String? {
        if (method.equals("Дистанционно", ignoreCase = true)) return "дистанционно"
        val parts = listOfNotNull(
            room.takeIf { it.isNotBlank() }?.let { "каб. $it" },
            building.takeIf { it.isNotBlank() },
        )
        return if (parts.isEmpty()) null else parts.joinToString(" · ")
    }

    /** «А, Б, В +2» — чтобы поток из 15 групп не растягивал карточку. */
    private fun shortList(items: List<String>, max: Int): String? {
        if (items.isEmpty()) return null
        return if (items.size <= max) items.joinToString(", ")
        else items.take(max).joinToString(", ") + " +${items.size - max}"
    }

    private fun roman(n: Int): String = if (n <= 0) "" else ROMAN.getOrNull(n - 1) ?: n.toString()

    /**
     * Номер пары по времени начала: точное совпадение со звонком, иначе ближайшая
     * пара, начавшаяся не позже (экзамен может начинаться не по звонку). null — времени нет.
     */
    private fun slotFor(isoDay: Int, start: String): Int? {
        if (start.isBlank()) return null
        val grid = if (isoDay == 6) SLOTS_SATURDAY else SLOTS_WEEKDAY
        grid.entries.firstOrNull { it.value.first == start }?.let { return it.key }
        val s = toMin(start)
        return grid.entries.filter { toMin(it.value.first) <= s }.maxByOrNull { toMin(it.value.first) }?.key
            ?: grid.keys.min()
    }

    private fun slotEnd(isoDay: Int, start: String): String? =
        (if (isoDay == 6) SLOTS_SATURDAY else SLOTS_WEEKDAY).values.firstOrNull { it.first == start }?.second

    private fun slotTime(isoDay: Int, n: Int): Pair<String, String> =
        (if (isoDay == 6) SLOTS_SATURDAY else SLOTS_WEEKDAY)[n] ?: ("" to "")

    private fun toMin(value: String): Int {
        val parts = value.split(':')
        return (parts.getOrNull(0)?.toIntOrNull() ?: 0) * 60 + (parts.getOrNull(1)?.toIntOrNull() ?: 0)
    }
}
