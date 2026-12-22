package com.schedule.app.data.repository

import com.schedule.app.data.model.LessonEntry
import com.schedule.app.data.model.ScheduleDay
import com.schedule.app.data.model.ScheduleFile
import com.schedule.app.data.model.ScheduleParseResult
import com.schedule.app.data.model.TeacherDay
import com.schedule.app.data.model.TeacherLessonEntry
import com.schedule.app.data.model.TeacherParseResult
import com.schedule.app.data.remote.BrsoApi
import com.schedule.app.util.Logger
import com.schedule.app.util.currentLocalDateTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.Clock
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus
import kotlinx.datetime.plus

// ─── BrsoRepository ──────────────────────────────────────────────────────────
// «Файлы» для БРСО — это ДНИ. Экран дней не ходит в сеть вообще: даты берутся
// из календаря. В сеть мы идём только когда:
//   • открыли выбор группы/преподавателя — один запрос на весь список, дальше
//     кеш на LIST_TTL_MS, поиск и показ — по локальному списку;
//   • выбрали конкретную группу/преподавателя — один запрос на окно из двух
//     недель, переключение дней внутри окна идёт из кеша (SCHEDULE_TTL_MS).
//
// Файл-день: downloadUrl = "brso:2026-12-18".

object BrsoRepository {

    private const val TAG = "BrsoRepo"
    const val URL_PREFIX = "brso:"

    private const val LIST_TTL_MS = 6 * 60 * 60 * 1000L
    private const val SCHEDULE_TTL_MS = 5 * 60 * 1000L

    /** Сколько групп опрашиваем ради времени звонков (см. observedBells). */
    private const val BELLS_MAX_PROBES = 10
    private const val BELLS_MIN_GROUPS = 3

    /** typesEducation колледжа в списке групп сайта. */
    private const val COLLEGE_TYPE = "SPO"

    private val DAY_NAMES = listOf(
        "Понедельник", "Вторник", "Среда", "Четверг", "Пятница", "Суббота", "Воскресенье",
    )
    private val ROMAN = listOf("I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX", "X")

    // Время пар из ответа API; таблица нужна только для «окон», где пары нет.
    val SLOTS = mapOf(
        1 to ("08:30" to "10:05"),
        2 to ("10:15" to "11:50"),
        3 to ("12:20" to "13:55"),
        4 to ("14:05" to "15:40"),
        5 to ("16:10" to "17:45"),
        6 to ("18:00" to "19:35"),
        7 to ("19:45" to "21:20"),
    )

    fun isBrsoFile(file: ScheduleFile): Boolean = file.downloadUrl.startsWith(URL_PREFIX)

    // ── Дни (без сети) ──────────────────────────────────────────────────────

    /** Дни с сегодняшнего до субботы следующей недели — ровно то, что покрывает окно API. */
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
        val monday = mondayOf(today)
        val last = monday.plus(13, DateTimeUnit.DAY)
        val result = mutableListOf<ScheduleFile>()
        var d = today
        while (d <= last) {
            if (d.dayOfWeek.ordinal != 6) result += fileFor(d, today)   // воскресенье пропускаем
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

    // ── Списки групп и преподавателей (кеш) ─────────────────────────────────

    private val listMutex = Mutex()
    private var groups: List<BrsoApi.Group> = emptyList()
    private var groupsAt = 0L
    private var teachers: List<Pair<String, BrsoApi.Teacher>> = emptyList()   // отображаемое имя → преподаватель
    private var teachersAt = 0L

    private fun nowMs(): Long = Clock.System.now().toEpochMilliseconds()

    private suspend fun ensureGroups(): List<BrsoApi.Group> = listMutex.withLock {
        if (groups.isNotEmpty() && nowMs() - groupsAt < LIST_TTL_MS) return@withLock groups
        val all = BrsoApi.groups()
        // Только колледж; если вдруг поле поменялось и никого не нашли — не оставляем пустой экран.
        val college = all.filter { it.typesEducation == COLLEGE_TYPE }
        groups = (if (college.isEmpty()) all else college).distinctBy { it.name }.sortedBy { it.name }
        groupsAt = nowMs()
        Logger.d(TAG, "группы: ${groups.size} (из ${all.size})")
        groups
    }

    private suspend fun ensureTeachers(): List<Pair<String, BrsoApi.Teacher>> = listMutex.withLock {
        if (teachers.isNotEmpty() && nowMs() - teachersAt < LIST_TTL_MS) return@withLock teachers
        val all = BrsoApi.teachers()
        val duplicated = all.groupingBy { it.fullName }.eachCount().filterValues { it > 1 }.keys
        teachers = all
            .map { t -> (if (t.fullName in duplicated) "${t.fullName} (№${t.id})" else t.fullName) to t }
            .sortedBy { it.first }
        teachersAt = nowMs()
        Logger.d(TAG, "преподаватели: ${teachers.size}")
        teachers
    }

    suspend fun groupNames(): List<String> = ensureGroups().map { it.name }

    suspend fun teacherNames(): List<String> = ensureTeachers().map { it.first }

    // ── Расписание (кеш окна из двух недель) ────────────────────────────────

    private class Cached(
        val at: Long,
        val byDate: Map<String, List<BrsoApi.Lesson>>,
        val coveredMondays: Set<LocalDate>,
    )

    private val scheduleMutex = Mutex()
    private val scheduleCache = mutableMapOf<String, Cached>()

    /** Окно из двух недель для группы/преподавателя (из кеша или с сайта). */
    private suspend fun windowFor(kind: String, id: Long, date: LocalDate): Cached =
        scheduleMutex.withLock {
            val key = "$kind:$id"
            val monday = mondayOf(date)
            val cached = scheduleCache[key]
            if (cached != null && nowMs() - cached.at < SCHEDULE_TTL_MS && monday in cached.coveredMondays) {
                Logger.d(TAG, "расписание $key → из кеша")
                return@withLock cached
            }
            val all = if (kind == "g") BrsoApi.groupSchedule(id, date) else BrsoApi.teacherSchedule(id, date)
            val fresh = Cached(
                at = nowMs(),
                byDate = all.groupBy { it.date },
                coveredMondays = setOf(monday, monday.plus(7, DateTimeUnit.DAY)),
            )
            scheduleCache[key] = fresh
            fresh
        }

    private suspend fun lessonsFor(kind: String, id: Long, date: LocalDate): List<BrsoApi.Lesson> =
        windowFor(kind, id, date).byDate[date.toString()].orEmpty()

    // ── Звонки ──────────────────────────────────────────────────────────────
    // Отдельного эндпоинта со звонками у БРСО нет, но каждая пара в ответе несёт
    // lessonNumber.timeStart/timeEnd — то есть реальное время звонка. Берём
    // расписание нескольких групп и для каждой пары «день недели + номер» выбираем
    // время, которое встретилось чаще всего — разовые пары вне сетки (зачёты,
    // консультации) не портят картину. Группы идут равномерным шагом по списку и
    // берутся, пока не наберётся хотя бы [BELLS_MIN_GROUPS] с парами: часть групп
    // (заочные, аспиранты) на неделе пуста, и один-два запроса могут вернуть ничего.

    /** День недели (ISO, 1..7) → номер пары → (начало, конец). */
    suspend fun observedBells(): Map<Int, Map<Int, Pair<String, String>>> {
        val all = ensureGroups()
        if (all.isEmpty()) return emptyMap()
        val today = currentLocalDateTime().date
        // Равномерно по списку, чтобы не упереться в подряд идущие пустые группы.
        val step = maxOf(1, all.size / BELLS_MAX_PROBES)
        val candidates = (all.indices step step).map { all[it] }.take(BELLS_MAX_PROBES)

        val lessons = mutableListOf<BrsoApi.Lesson>()
        var probed = 0
        var withLessons = 0
        for (g in candidates) {
            probed++
            val got = try {
                windowFor("g", g.id, today).byDate.values.flatten()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.d(TAG, "звонки: группа ${g.name} не загрузилась — ${e.message}")
                emptyList()
            }
            if (got.isNotEmpty()) {
                lessons += got
                withLessons++
            }
            if (withLessons >= BELLS_MIN_GROUPS) break
        }
        if (lessons.isEmpty()) throw Exception("БРСО: не удалось получить время звонков")

        val votes = mutableMapOf<Pair<Int, Int>, MutableMap<Pair<String, String>, Int>>()
        for (l in lessons) {
            if (l.timeStart.isBlank() || l.timeEnd.isBlank()) continue
            val day = runCatching { LocalDate.parse(l.date).dayOfWeek.ordinal + 1 }.getOrNull() ?: continue
            val bucket = votes.getOrPut(day to l.num) { mutableMapOf() }
            val time = l.timeStart to l.timeEnd
            bucket[time] = (bucket[time] ?: 0) + 1
        }
        Logger.d(TAG, "звонки: ${lessons.size} пар, групп с парами $withLessons из $probed, ${votes.size} слотов")

        return votes.entries
            .groupBy({ it.key.first }, { it.key.second to it.value.maxBy { e -> e.value }.key })
            .mapValues { (_, pairs) -> pairs.toMap() }
    }

    // ── Группа → день ───────────────────────────────────────────────────────

    /**
     * Пустой день возвращается как Found с пустым списком пар — решать, что
     * показать («пар нет»), должен вызывающий.
     */
    suspend fun groupDay(groupName: String, file: ScheduleFile): ScheduleParseResult {
        val group = ensureGroups().firstOrNull { it.name == groupName } ?: return ScheduleParseResult.NotFound
        val date = dateOf(file)
        val lessons = lessonsFor("g", group.id, date).distinctBy { it.id }
        val byNum = lessons.groupBy { it.num }

        val entries = mutableListOf<LessonEntry>()
        if (byNum.isNotEmpty()) {
            for (n in byNum.keys.min()..byNum.keys.max()) {
                val atSlot = byNum[n]
                if (atSlot.isNullOrEmpty()) {
                    val (s, e) = slotTime(n)
                    entries += LessonEntry(
                        num = roman(n), timeStart = s, timeEnd = e, breakStart = null, breakEnd = null,
                        startMin = toMin(s), endMin = toMin(e),
                        subject = "", teacher = null, room = null, isWindow = true,
                    )
                } else {
                    for (l in atSlot.sortedBy { it.discipline }) {
                        entries += LessonEntry(
                            num = roman(n), timeStart = l.timeStart, timeEnd = l.timeEnd,
                            breakStart = null, breakEnd = null,
                            startMin = toMin(l.timeStart), endMin = toMin(l.timeEnd),
                            subject = subjectOf(l),
                            teacher = shortList(l.teachers, 3),
                            room = shortList(l.rooms, 2),
                            isWindow = false,
                        )
                    }
                }
            }
        }
        return ScheduleParseResult.Found(
            ScheduleDay(header = "${file.dayLabel} · ${file.dateLabel}", lessons = entries, isToday = file.isToday)
        )
    }

    // ── Преподаватель → день ────────────────────────────────────────────────

    suspend fun teacherDay(teacherName: String, file: ScheduleFile): TeacherParseResult {
        val teacher = ensureTeachers().firstOrNull { it.first == teacherName }?.second
            ?: return TeacherParseResult.NotFound
        val date = dateOf(file)
        val lessons = lessonsFor("t", teacher.id, date).distinctBy { it.id }
        if (lessons.isEmpty()) return TeacherParseResult.NotFound

        // Потоковая лекция приходит отдельной записью на каждую группу — склеиваем
        // в одну карточку со списком групп.
        val merged = lessons
            .groupBy { listOf(it.num, it.disciplineId, it.type, it.rooms.joinToString("|")) }
            .values
            .map { same ->
                val l = same.first()
                TeacherLessonEntry(
                    num = roman(l.num), timeStart = l.timeStart, timeEnd = l.timeEnd,
                    breakStart = null, breakEnd = null,
                    startMin = toMin(l.timeStart), endMin = toMin(l.timeEnd),
                    group = shortList(same.map { it.group }.filter { it.isNotEmpty() }.distinct().sorted(), 3).orEmpty(),
                    subject = subjectOf(l),
                    room = shortList(l.rooms, 2),
                )
            }
            .sortedWith(compareBy({ it.startMin }, { it.subject }))

        return TeacherParseResult.Found(
            TeacherDay(header = "${file.dayLabel} · ${file.dateLabel}", lessons = merged, isToday = file.isToday)
        )
    }

    // ── Утилиты ─────────────────────────────────────────────────────────────

    fun clearCache() {
        Logger.d(TAG, "clearCache()")
        groups = emptyList(); groupsAt = 0L
        teachers = emptyList(); teachersAt = 0L
        scheduleCache.clear()
    }

    private fun subjectOf(l: BrsoApi.Lesson): String =
        if (l.type.isBlank()) l.discipline else "${l.discipline} (${l.type})"

    /** «А, Б, В +2» — чтобы поток из 15 групп не растягивал карточку. */
    private fun shortList(items: List<String>, max: Int): String? {
        if (items.isEmpty()) return null
        return if (items.size <= max) items.joinToString(", ")
        else items.take(max).joinToString(", ") + " +${items.size - max}"
    }

    private fun roman(n: Int): String = ROMAN.getOrNull(n - 1) ?: n.toString()

    private fun slotTime(n: Int): Pair<String, String> = SLOTS[n] ?: ("" to "")

    private fun toMin(value: String): Int {
        val parts = value.split(':')
        return (parts.getOrNull(0)?.toIntOrNull() ?: 0) * 60 + (parts.getOrNull(1)?.toIntOrNull() ?: 0)
    }
}
