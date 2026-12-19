package com.schedule.app.data.repository

import com.schedule.app.data.model.BellsTable
import com.schedule.app.data.model.College
import com.schedule.app.data.prefs.PrefsStorage
import com.schedule.app.util.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.Clock

// ─── BellsRepository ─────────────────────────────────────────────────────────
// Откуда экран звонков берёт время:
//   • СаМеК — встроенная таблица, в сеть не ходим (звонки там не меняются);
//   • остальные колледжи — время приходит с их сайта; последний удачный ответ
//     сохраняется в настройки, чтобы без сети показывалось то, что было известно
//     в прошлый раз, а не «вшитое» значение.
//
// cached() — мгновенно и без сети (экран открывается сразу),
// sync()   — идёт на сайт и возвращает свежую таблицу (или null, если не вышло
//            или синхронизировать нечего).

object BellsRepository {

    private const val TAG = "BellsRepo"
    private const val TTL_MS = 6 * 60 * 60 * 1000L

    private class Entry(val at: Long, val table: BellsTable)

    // Неизменяемая карта, которую подменяем целиком: cached() читает её из UI-потока,
    // а sync() пишет из фонового — так никакой блокировки на чтении не нужно.
    private var memory: Map<College, Entry> = emptyMap()
    private val mutex = Mutex()

    private fun prefsKey(college: College) = "bells_${college.name}"
    private fun nowMs(): Long = Clock.System.now().toEpochMilliseconds()

    /** Встроенная таблица колледжа — то, что показываем, пока с сайта ничего не пришло. */
    fun default(college: College): BellsTable = when (college) {
        College.CAMEK -> BellsTable.camek()
        College.SSEU -> BellsTable.uniform(BrsoRepository.SLOTS)
        // Будни и суббота у ПГУТИ различаются, так что и встроенный вариант двухвкладочный.
        College.PSUTI -> BellsTable.fromObserved(PsutiRepository.defaultBells(), PsutiRepository.SLOTS_WEEKDAY)
            ?.copy(synced = false) ?: BellsTable.uniform(PsutiRepository.SLOTS_WEEKDAY)
    }

    /** Время, которое запрошенный колледж «умеет» отдавать с сайта. */
    private fun fallbackSlots(college: College): Map<Int, Pair<String, String>> = when (college) {
        College.CAMEK -> emptyMap()
        College.SSEU -> BrsoRepository.SLOTS
        College.PSUTI -> PsutiRepository.SLOTS_WEEKDAY
    }

    /** Память → сохранённое с прошлой синхронизации → встроенное. Без сети. */
    fun cached(college: College): BellsTable {
        memory[college]?.let { return it.table }
        val saved = PrefsStorage.getString(prefsKey(college), "")
        if (saved.isNotEmpty()) BellsTable.decode(saved, synced = true)?.let { return it }
        return default(college)
    }

    /**
     * Идёт на сайт колледжа за временем звонков. null — если у колледжа нет
     * удалённого источника (СаМеК) или запрос не удался (тогда остаётся [cached]).
     */
    suspend fun sync(college: College): BellsTable? = mutex.withLock {
        memory[college]?.let { if (nowMs() - it.at < TTL_MS) return@withLock it.table }

        try {
            val observed = when (college) {
                College.CAMEK -> return@withLock null          // локальное расписание
                College.SSEU -> BrsoRepository.observedBells()
                College.PSUTI -> PsutiRepository.observedBells()
            }
            val table = BellsTable.fromObserved(observed, fallbackSlots(college))
            if (table == null) {
                Logger.d(TAG, "${college.name}: сайт не вернул времён звонков")
                return@withLock null
            }
            memory = memory + (college to Entry(nowMs(), table))
            PrefsStorage.putString(prefsKey(college), table.encode())
            Logger.d(TAG, "${college.name}: звонки обновлены, вариантов ${table.variants.size}")
            table
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.d(TAG, "${college.name}: не удалось обновить звонки — ${e.message}")
            null
        }
    }

    /** Сбрасывает только оперативный кеш; сохранённое в настройках остаётся для офлайна. */
    fun clearCache() {
        Logger.d(TAG, "clearCache()")
        memory = emptyMap()
    }
}
