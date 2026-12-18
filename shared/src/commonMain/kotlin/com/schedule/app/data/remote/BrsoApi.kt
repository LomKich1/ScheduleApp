package com.schedule.app.data.remote

import com.schedule.app.util.Logger
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull

// ─── БРСО (brso.sseu.ru) — публичный API расписания ──────────────────────────
// Все эндпоинты /schedule-board-public/* отвечают без авторизации (проверено:
// запрос без заголовка Authorization возвращает 200). Сайт сам тоже не
// пагинирует: список групп/преподавателей скачивается один раз целиком, а
// «подгрузка при прокрутке» и поиск — на стороне интерфейса. Поэтому нагрузку
// на сервер снижает кеш в BrsoRepository, а не пагинация.
//
// Расписание по группе/преподавателю отдаётся окном из ДВУХ недель: неделя
// запрошенной даты (firstWeek) + следующая (secondWeek). Один запрос покрывает
// 12 учебных дней.

object BrsoApi {

    private const val TAG = "BrsoApi"
    private const val BASE = "https://brso.sseu.ru/api/v1/schedule-board-public"
    private const val USER_AGENT = "ScheduleApp/1.0"

    // Список преподавателей весит ~1.7 МБ — таймаут запроса с запасом.
    private val client = createPlatformHttpClient(connectTimeoutMs = 12_000, requestTimeoutMs = 60_000)
    private val json = Json { ignoreUnknownKeys = true }

    data class Group(val id: Long, val name: String, val typesEducation: String)

    /** [fullName] — «Трошина Елена Павловна», [fio] — «Трошина Е.П.». */
    data class Teacher(val id: Long, val fullName: String, val fio: String)

    /** Одна пара из ответа (и для группы, и для преподавателя — формат общий). */
    data class Lesson(
        val id: Long,
        val date: String,          // "2026-12-18"
        val num: Int,              // 1..7
        val timeStart: String,     // "08:30"
        val timeEnd: String,       // "10:05"
        val disciplineId: Long,
        val discipline: String,
        val type: String,          // "Лекции", "Практические", "Зачет"…
        val group: String,         // "ПУБА23о1"
        val teachers: List<String>, // fio; при замене — заменяющий преподаватель
        val rooms: List<String>,   // "422", "3 поточная"
    )

    suspend fun groups(): List<Group> {
        val arr = getJson("/groups").jsonArray
        return arr.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val id = o.long("id") ?: return@mapNotNull null
            val name = o.str("name")?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            Group(id, name, o.str("typesEducation").orEmpty())
        }
    }

    suspend fun teachers(): List<Teacher> {
        val arr = getJson("/teachers").jsonArray
        return arr.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val id = o.long("id") ?: return@mapNotNull null
            val full = o.str("teacher")?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            Teacher(id, full, o.str("fio")?.trim()?.takeIf { it.isNotEmpty() } ?: full)
        }
    }

    suspend fun groupSchedule(groupId: Long, date: LocalDate): List<Lesson> =
        parseLessons(getJson("/by-group-test?groupId=$groupId&scheduleWeek=CURRENT&date=$date"))

    suspend fun teacherSchedule(teacherId: Long, date: LocalDate): List<Lesson> =
        parseLessons(getJson("/by-teacher-test?teacherId=$teacherId&scheduleWeek=CURRENT&date=$date"))

    // ── HTTP ────────────────────────────────────────────────────────────────

    private suspend fun getJson(path: String): kotlinx.serialization.json.JsonElement {
        val url = BASE + path
        Logger.d(TAG, "GET $url")
        val response = client.get(url) {
            header(HttpHeaders.UserAgent, USER_AGENT)
            header(HttpHeaders.Accept, "application/json")
        }
        val body = response.bodyAsText()
        Logger.d(TAG, "← HTTP ${response.status.value}, ${body.length} символов")
        if (!response.status.isSuccess()) {
            throw Exception("БРСО: HTTP ${response.status.value}")
        }
        // Парсинг больших списков (до ~2 МБ) — не на главном потоке.
        return withContext(Dispatchers.Default) {
            try {
                json.parseToJsonElement(body)
            } catch (e: Exception) {
                throw Exception("БРСО: неверный формат ответа — ${e.message}")
            }
        }
    }

    // ── Разбор ответа расписания ────────────────────────────────────────────

    private fun parseLessons(root: kotlinx.serialization.json.JsonElement): List<Lesson> {
        val obj = root as? JsonObject ?: return emptyList()
        return buildList {
            for (weekKey in listOf("firstWeek", "secondWeek")) {
                val arr = (obj[weekKey] as? JsonObject)?.get("lessons") as? JsonArray ?: continue
                for (el in arr) {
                    val lesson = runCatching { parseLesson(el.jsonObject) }.getOrNull()
                    if (lesson != null) add(lesson)
                }
            }
        }
    }

    private fun parseLesson(o: JsonObject): Lesson? {
        val date = o.str("date") ?: return null
        val ln = o["lessonNumber"] as? JsonObject ?: return null
        val num = (ln["number"] as? JsonPrimitive)?.intOrNull ?: return null
        val start = ln.str("timeStart")?.take(5) ?: return null
        val end = ln.str("timeEnd")?.take(5) ?: return null

        val wp = o["workPlan"] as? JsonObject
        val disc = wp?.get("discipline") as? JsonObject
        val discipline = (disc?.str("fullName") ?: disc?.str("name")).orEmpty().trim()
        val type = ((wp?.get("lessonTypes") as? JsonObject)?.str("name")).orEmpty().trim().trimEnd('.')
        val group = ((wp?.get("group") as? JsonObject)?.str("name")).orEmpty().trim()

        // При замене показываем заменяющего, а не штатного преподавателя.
        val replacement = o["replacementTeacher"] as? JsonObject
        val teacherObjs: List<JsonObject> =
            if (replacement != null) listOf(replacement)
            else (o["teachers"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
        val teachers = teacherObjs
            .mapNotNull { (it.str("fio") ?: it.str("teacher"))?.trim() }
            .filter { it.isNotEmpty() }

        val rooms = (o["audiences"] as? JsonArray).orEmpty()
            .mapNotNull { it as? JsonObject }
            .mapNotNull { a -> (a.str("name") ?: a.str("itemName")?.substringBefore(';'))?.trim() }
            .filter { it.isNotEmpty() }

        return Lesson(
            id = o.long("id") ?: 0L,
            date = date,
            num = num,
            timeStart = start,
            timeEnd = end,
            disciplineId = disc?.long("id") ?: 0L,
            discipline = discipline,
            type = type,
            group = group,
            teachers = teachers,
            rooms = rooms,
        )
    }

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull
}
