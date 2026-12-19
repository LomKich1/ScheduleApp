package com.schedule.app.data.remote

import com.schedule.app.util.Logger
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess

// ─── ПГУТИ, Колледж связи (lk.ks.psuti.ru) ───────────────────────────────────
// У сайта нет API: все страницы — обычный HTML, открываются без авторизации и
// куки (проверено по записи браузера). Сюда вынесены только запросы; разбор
// страниц — в PsutiHtmlParser, кеш и сборка расписания — в PsutiRepository.

object PsutiApi {

    private const val TAG = "PsutiApi"
    private const val BASE = "https://lk.ks.psuti.ru/"
    private const val USER_AGENT = "Mozilla/5.0 (compatible; ScheduleApp/1.0)"

    private val client = createPlatformHttpClient(connectTimeoutMs = 12_000, requestTimeoutMs = 30_000)

    suspend fun groupsPage(): String = get("?mn=2")

    suspend fun teachersPage(): String = get("?mn=3")

    /**
     * Неделя расписания. [mn]: 2 — группа, 3 — преподаватель. [wk] == null — текущая
     * неделя сайта; иначе порядковый номер недели из ссылок «предыдущая/следующая».
     */
    suspend fun schedulePage(mn: Int, id: Long, wk: Int?): String =
        get("?mn=$mn&obj=$id" + if (wk != null) "&wk=$wk" else "")

    private suspend fun get(query: String): String {
        val url = BASE + query
        Logger.d(TAG, "GET $url")
        val response = client.get(url) {
            header(HttpHeaders.UserAgent, USER_AGENT)
            header(HttpHeaders.Accept, "text/html")
        }
        val body = response.bodyAsText()
        Logger.d(TAG, "← HTTP ${response.status.value}, ${body.length} символов")
        if (!response.status.isSuccess()) {
            throw Exception("ПГУТИ: HTTP ${response.status.value}")
        }
        return body
    }
}
