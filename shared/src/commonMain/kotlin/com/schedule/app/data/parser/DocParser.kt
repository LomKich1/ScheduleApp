package com.schedule.app.data.parser

import com.schedule.app.data.model.LessonEntry
import com.schedule.app.data.model.ScheduleDay
import com.schedule.app.data.model.ScheduleParseResult
import com.schedule.app.data.model.TeacherDay
import com.schedule.app.data.model.TeacherLessonEntry
import com.schedule.app.data.model.TeacherParseResult
import com.schedule.app.util.currentLocalDateTime

// ══════════════════════════════════════════════════════════════════════════════
//  DocParser  —  OLE2 / .doc  →  List<ScheduleDay>
//
//  Надёжные отличия от старого:
//  1. readSectors() не уходит в бесконечный цикл при битых FAT-цепочках
//  2. getCells() не дропает ячейки с «некрасивым» соотношением символов
//  3. parseDoc() находит блок расписания даже если заголовок без "Расписание"
//  4. buildScheduleDay() правильно обрабатывает пустые ячейки (Окно)
//  5. parseTeacher() — отдельная, чистая функция
// ══════════════════════════════════════════════════════════════════════════════

// ── Файловые хелперы: little-endian чтение из ByteArray ─────────────────────
// Объявлены на уровне файла (не внутри object), чтобы были доступны
// и из DocParser, и из вложенного класса Ole2Reader (вложенный класс
// в Kotlin не имеет доступа к членам родительского object).

private fun u16(data: ByteArray, off: Int): Int =
    (data[off].toInt() and 0xFF) or
    ((data[off + 1].toInt() and 0xFF) shl 8)

private fun u32(data: ByteArray, off: Int): Long =
    (data[off].toLong() and 0xFF) or
    ((data[off + 1].toLong() and 0xFF) shl 8) or
    ((data[off + 2].toLong() and 0xFF) shl 16) or
    ((data[off + 3].toLong() and 0xFF) shl 24)

private fun i64(data: ByteArray, off: Int): Long {
    var value = 0L
    repeat(8) { index -> value = value or ((data[off + index].toLong() and 0xff) shl (index * 8)) }
    return value
}

private fun decodeWindows1251(data: ByteArray, offset: Int, length: Int): String = buildString(length) {
    for (index in offset until offset + length) {
        val byte = data[index].toInt() and 0xff
        append(
            when (byte) {
                in 0x00..0x7f -> byte.toChar()
                in 0xc0..0xdf -> ('А'.code + byte - 0xc0).toChar()
                in 0xe0..0xff -> ('а'.code + byte - 0xe0).toChar()
                0xa8 -> 'Ё'
                0xb8 -> 'ё'
                0x85 -> '…'
                0x91, 0x92 -> '’'
                0x93, 0x94 -> '”'
                0x96, 0x97 -> '—'
                0xa0 -> ' '
                0xab -> '«'
                0xb9 -> '№'
                0xbb -> '»'
                else -> byte.toChar()
            },
        )
    }
}

private fun decodeUtf16Le(data: ByteArray, offset: Int, length: Int): String = buildString(length / 2) {
    var index = offset
    val end = (offset + length).coerceAtMost(data.size)
    while (index + 1 < end) {
        append(((data[index].toInt() and 0xff) or ((data[index + 1].toInt() and 0xff) shl 8)).toChar())
        index += 2
    }
}

object DocParser {

    // Реальные файлы расписания — десятки/сотни КБ. 5 МБ — щедрый запас на
    // случай нестандартного файла, но при этом отсекает битые/подменённые/
    // случайно залитые не те файлы ДО того, как весь Ole2Reader полезет их
    // разбирать и раздует память телефона одним большим аллоком.
    //
    // Примечание: это повторное применение фикса — он предлагался в самом
    // начале одной из прошлых сессий, но тогда не долетел до коммита
    // (обсуждение переключилось на другую тему раньше, чем файлы скопировали).
    const val MAX_DOC_SIZE_BYTES = 5L * 1024 * 1024

    // ── Расписание звонков ────────────────────────────────────────────────────
    // [timeStart, timeEnd, breakStart?, breakEnd?]
    // Идентичны BELLS_MON / BELLS_TUE в BellsScreen.kt.
    // Суббота больше не отдельное расписание — с 2026-2027 уч. года
    // объединена с Вт-Пт (см. bellsForFile ниже).

    private val BELLS_MON = mapOf(
        "I"   to listOf("09:00", "09:45", "09:50", "10:35"),
        "II"  to listOf("10:45", "11:30", "11:35", "12:20"),
        "III" to listOf("12:40", "13:25", "13:30", "14:15"),
        "IV"  to listOf("14:25", "15:10", "15:15", "16:00"),
        "V"   to listOf("16:10", "16:55", "17:00", "17:45"),
        "VI"  to listOf("17:55", "18:40", "18:45", "19:30"),
    )
    private val BELLS_TUE = mapOf(
        "I"   to listOf("08:30", "09:15", "09:20", "10:05"),
        "II"  to listOf("10:15", "11:00", "11:05", "11:50"),
        "III" to listOf("12:10", "12:55", "13:00", "13:45"),
        "IV"  to listOf("13:55", "14:40", "14:45", "15:30"),
        "V"   to listOf("15:40", "16:25", "16:30", "17:15"),
        "VI"  to listOf("17:25", "18:10", "18:15", "19:00"),
    )

    private val ROMAN = setOf("I", "II", "III", "IV", "V", "VI")
    private val GRP_RE = Regex("""^\d{0,2}[А-ЯЁа-яёA-Za-z]{1,6}-?\d-\d{2}$""")
    private val HDR_RE = Regex("расписание занятий", RegexOption.IGNORE_CASE)

    // ── OLE2: читает один named-стрим целиком ───────────────────────────────
    // Возвращает Triple(streamBytes, fatList, sectorSize) — fat/sectorSize нужны
    // вызывающему коду, чтобы не парсить заголовок повторно для других стримов.

    private class Ole2Reader(private val data: ByteArray) {
        val sectorSize: Int
        private val fat: List<Long>
        private val dirEntries: List<DirEntry>

        data class DirEntry(val name: String, val startSector: Long, val size: Long)

        init {
            sectorSize = 1 shl u16(data, 30)

            val numFatSectors = u32(data, 44).toInt()
            val difat = mutableListOf<Long>()
            for (i in 0 until minOf(109, numFatSectors)) {
                val v = u32(data, 76 + i * 4)
                if (v >= 0xFFFFFFFCL) break
                difat.add(v)
            }

            val fatList = mutableListOf<Long>()
            for (sn in difat) {
                val off = 512 + sn.toInt() * sectorSize
                if (off + sectorSize > data.size) continue
                var i = 0
                while (i * 4 + 4 <= sectorSize) {
                    fatList.add(u32(data, off + i * 4))
                    i++
                }
            }
            fat = fatList

            val dirSector = u32(data, 48)
            val dirBytes = readChain(dirSector)
            val entries = mutableListOf<DirEntry>()
            val entryCount = dirBytes.size / 128
            for (i in 0 until entryCount) {
                val e = dirBytes.copyOfRange(i * 128, (i + 1) * 128)
                if (e.size < 128) break
                val nl = (e[64].toInt() and 0xFF) or ((e[65].toInt() and 0xFF) shl 8)
                if (nl < 2) continue
                val name = runCatching { decodeUtf16Le(e, 0, nl - 2) }
                    .getOrNull() ?: continue
                val start = u32(e, 116)
                val size = i64(e, 120)
                entries += DirEntry(name, start, size)
            }
            dirEntries = entries
        }

        fun readChain(startSec: Long, maxBytes: Int = 0): ByteArray {
            val chunks = mutableListOf<ByteArray>()
            var total = 0
            var sec = startSec
            val visited = mutableSetOf<Long>()
            while (sec < 0xFFFFFFFCL && sec !in visited) {
                visited += sec
                val off = 512 + sec.toInt() * sectorSize
                if (off >= data.size) break
                val len = minOf(sectorSize, data.size - off)
                chunks += data.copyOfRange(off, off + len)
                total += len
                if (maxBytes > 0 && total >= maxBytes) break
                sec = if (sec < fat.size) fat[sec.toInt()] else 0xFFFFFFFEL
            }
            val limit = if (maxBytes > 0) minOf(total, maxBytes) else total
            val out = ByteArray(limit)
            var pos = 0
            for (c in chunks) {
                val take = minOf(c.size, out.size - pos)
                c.copyInto(out, destinationOffset = pos, endIndex = take)
                pos += take
                if (pos >= out.size) break
            }
            return out
        }

        /** Читает стрим по имени (например "WordDocument", "1Table", "0Table"). */
        fun readStream(name: String): ByteArray? {
            val entry = dirEntries.firstOrNull { it.name == name } ?: return null
            if (entry.startSector < 0 || entry.size <= 0) return ByteArray(0)
            return readChain(entry.startSector, entry.size.toInt())
        }
    }

    // ── 1. OLE2 → строка текста (с учётом piece table / CLX) ────────────────
    // Наивное чтение fcMin..fcMin+ccpText*2 работает только для однокускового
    // документа. Реальные .doc почти всегда multi-piece (правки, вставки) —
    // нужно собирать текст через PlcPcd (Piece table) из стрима *Table.

    fun extractText(data: ByteArray): String {
        // Второй рубеж защиты (первый — проверка размера при скачивании в
        // YandexDiskApi). Нужен на случай, если сервер не прислал
        // Content-Length или соврал — тут data уже в памяти, но хотя бы не
        // даём Ole2Reader раздувать её ещё сильнее на разборе.
        if (data.size > MAX_DOC_SIZE_BYTES) return ""

        val sig = byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11.toByte(), 0xE0.toByte(),
                              0xA1.toByte(), 0xB1.toByte(), 0x1A.toByte(), 0xE1.toByte())
        if (data.size < 512) return ""
        if (sig.indices.any { data[it] != sig[it] }) return ""

        val ole = runCatching { Ole2Reader(data) }.getOrNull() ?: return ""
        val wd  = ole.readStream("WordDocument") ?: return ""
        if (wd.size < 0x200) return ""

        // fWhichTblStm — бит 9 (0x0200) в FIB flags (offset 0x0A) выбирает
        // между "0Table" и "1Table" (зависит от того, сохранён файл как
        // черновик правок или финально).
        val flags = u16(wd, 0x0A)
        val fWhichTblStm = (flags shr 9) and 1
        val tableName = if (fWhichTblStm == 1) "1Table" else "0Table"
        val table = ole.readStream(tableName)
            ?: ole.readStream(if (tableName == "1Table") "0Table" else "1Table")

        // fcClx/lcbClx лежат в fibRgFcLcb97, смещение 0x1A2 от начала WordDocument
        if (table != null && wd.size >= 0x1A2 + 8) {
            val fcClx  = u32(wd, 0x1A2).toInt()
            val lcbClx = u32(wd, 0x1A6).toInt()
            if (fcClx >= 0 && lcbClx > 0 && fcClx + lcbClx <= table.size) {
                val text = extractTextViaClx(wd, table, fcClx, lcbClx)
                if (text.isNotBlank()) return text
            }
        }

        // Фоллбэк: если CLX не нашёлся/повреждён — наивное однокусковое чтение
        val fcMin   = u32(wd, 24).toInt()
        val ccpText = u32(wd, 28).toInt()
        val start = fcMin.coerceIn(0, wd.size)
        val end   = (start + ccpText * 2).coerceAtMost(wd.size)
        if (start >= end) return ""
        return runCatching { decodeUtf16Le(wd, start, end - start) }
            .getOrElse { "" }
    }

    /**
     * Разбирает Clx → Pcdt → PlcPcd и собирает полный текст документа,
     * склеивая все piece'ы в порядке их CP (character position).
     * Каждый piece читается либо как cp1251 (сжатый, 1 байт/символ),
     * либо как UTF-16LE (несжатый, 2 байта/символ) — определяется битом
     * компрессии в fc (старший бит после маскирования 0x40000000).
     */
    private fun extractTextViaClx(wd: ByteArray, table: ByteArray, fcClx: Int, lcbClx: Int): String {
        val clx = table.copyOfRange(fcClx, fcClx + lcbClx)

        // Clx = последовательность Prc (tag=1) и Pcdt (tag=2, ровно один)
        var i = 0
        var pcdt: ByteArray? = null
        while (i < clx.size) {
            when (clx[i].toInt() and 0xFF) {
                1 -> {
                    if (i + 3 > clx.size) break
                    val size = u16(clx, i + 1)
                    i += 3 + size
                }
                2 -> {
                    if (i + 5 > clx.size) break
                    val size = u32(clx, i + 1).toInt()
                    val from = i + 5
                    val to = (from + size).coerceAtMost(clx.size)
                    pcdt = clx.copyOfRange(from, to)
                    i = to
                }
                else -> i = clx.size // неизвестный тег — останавливаемся
            }
        }
        val pcdtBytes = pcdt ?: return ""
        if (pcdtBytes.size < 4) return ""

        // PlcPcd: (n+1) x int32 CP-границы, затем n x 8-byte PCD
        val n = (pcdtBytes.size - 4) / 12
        if (n <= 0) return ""

        val sb = StringBuilder()
        for (k in 0 until n) {
            val cpStart = u32(pcdtBytes, k * 4).toInt()
            val cpEnd   = u32(pcdtBytes, (k + 1) * 4).toInt()
            val nChars  = cpEnd - cpStart
            if (nChars <= 0) continue

            val pcdOff = 4 * (n + 1) + k * 8
            if (pcdOff + 8 > pcdtBytes.size) break
            val fcRaw = u32(pcdtBytes, pcdOff + 2).toInt()
            val isCompressed = (fcRaw shr 30) and 1 == 1
            val fc = fcRaw and 0x3FFFFFFF

            val piece = if (isCompressed) {
                // 1 байт/символ, обычно cp1252/cp1251; смещение в потоке = fc/2
                val byteOff = fc / 2
                val end = (byteOff + nChars).coerceAtMost(wd.size)
                if (byteOff >= wd.size || byteOff >= end) "" else
                    runCatching { decodeWindows1251(wd, byteOff, end - byteOff) }
                        .getOrElse { "" }
            } else {
                val byteOff = fc
                val end = (byteOff + nChars * 2).coerceAtMost(wd.size)
                if (byteOff >= wd.size || byteOff >= end) "" else
                    runCatching { decodeUtf16Le(wd, byteOff, end - byteOff) }
                        .getOrElse { "" }
            }
            sb.append(piece)
        }
        return sb.toString()
    }

    // ── 2. Текст → ячейки таблицы ────────────────────────────────────────────
    // Разделитель ячеек в Word-таблицах — символ \x07

    fun getCells(data: ByteArray): List<String> {
        val raw = extractText(data)
        if (raw.isEmpty()) return emptyList()

        return raw.split('\u0007').map { cell ->
            cell
                .replace('\r', '\n')
                // Убираем непечатные управляющие символы (кроме \t и \n)
                .replace(Regex("[\u0000-\u0008\u000B\u000C\u000E-\u001F\u007F]"), "")
                .lines()
                .joinToString("\n") { it.trim() }
                .trim()
                // Сворачиваем 3+ подряд пустых строк в двойной перевод
                .replace(Regex("\n{3,}"), "\n\n")
        }
    }

    // ── 3. Ячейки → расписание группы ────────────────────────────────────────

    /**
     * Ищет в ячейках блок "Расписание занятий", находит колонку [group],
     * возвращает пары [(roman, lessonText)].
     *
     * Логика:
     *  - Сканируем ячейки, ищем ту, что содержит "Расписание занятий" (HDR_RE)
     *  - После заголовка ищем строку с группами (ячейки вида ГР-1-24)
     *  - Определяем offset колонки нашей группы
     *  - Дальше: строки с римскими цифрами — номера пар; берём ячейку [ri + offset]
     */
    fun parseDoc(data: ByteArray, group: String): Pair<List<Pair<String, String>>, String> {
        val cells = getCells(data)
        if (cells.isEmpty()) return emptyList<Pair<String, String>>() to ""

        val normGroup = normalize(group)

        // Находим все индексы заголовков блоков расписания
        val hdrIndices = cells.indices.filter { HDR_RE.containsMatchIn(cells[it]) }
        if (hdrIndices.isEmpty()) return emptyList<Pair<String, String>>() to ""

        // Добавляем sentinel в конец
        val boundaries = hdrIndices + listOf(cells.size)

        for (bi in 0 until boundaries.size - 1) {
            val blockStart = boundaries[bi]
            val blockEnd   = boundaries[bi + 1]

            // Ищем строку с группами: первая ячейка после заголовка, где есть GRP_RE
            var groupRowStart = blockStart + 1
            while (groupRowStart < blockEnd && !looksLikeGroup(cells[groupRowStart])) {
                groupRowStart++
            }
            if (groupRowStart >= blockEnd) continue

            // Собираем все ячейки-группы подряд (одна строка таблицы = несколько ячеек)
            var groupRowEnd = groupRowStart
            while (groupRowEnd < blockEnd && looksLikeGroup(cells[groupRowEnd])) {
                groupRowEnd++
            }

            // Ищем нашу группу
            val colIdx = (groupRowStart until groupRowEnd).firstOrNull {
                normalize(cells[it]) == normGroup
            } ?: continue

            // Смещение колонки данных урока относительно ячейки с римской цифрой.
            // Между строкой "I/II/..." и строкой групп есть техническая ячейка-
            // разделитель (там, где у самой строки с номером пары стоит сама
            // римская цифра) — поэтому реальные данные смещены на +1 относительно
            // (позиция группы в своей строке).
            val offset = (colIdx - groupRowStart) + 1

            // Заголовок (день/дата) — строка, содержащая "Расписание занятий";
            // перед ней может стоять «Утверждаю» / ФИО директора — их пропускаем.
            val headerLine = cells[blockStart]
                .lines()
                .firstOrNull { HDR_RE.containsMatchIn(it) }
                ?.trim()
                ?: cells[blockStart].lines().firstOrNull { it.isNotBlank() }?.trim()
                ?: ""

            // Собираем пары: ячейки с римской цифрой — начало строки таблицы
            val result = mutableListOf<Pair<String, String>>()
            val seenRoman = mutableSetOf<String>()
            var ri = groupRowEnd
            while (ri < blockEnd) {
                val cell = cells[ri].trim()
                if (cell in ROMAN && cell !in seenRoman) {
                    seenRoman += cell
                    val lessonIdx = ri + offset
                    val lessonText = if (lessonIdx < blockEnd) cells[lessonIdx].trim() else ""
                    result += cell to lessonText
                }
                ri++
            }

            if (result.isNotEmpty()) return result to headerLine
        }

        return emptyList<Pair<String, String>>() to ""
    }

    // ── 4. Пары → ScheduleDay ─────────────────────────────────────────────────
    //
    // isNow / isNext / remainText / progressPct больше НЕ вычисляются здесь.
    // Живые значения считаются в ScheduleScreen через ScheduleViewModel.clockMin
    // каждые 30 секунд — иначе они замерзают на момент открытия файла.

    fun buildScheduleDay(
        rawPairs: List<Pair<String, String>>,
        headerLine: String,
        fileName: String,
    ): ScheduleDay? {
        if (rawPairs.isEmpty()) return null

        val bells   = bellsForFile(fileName)
        val isToday = checkIsToday(headerLine)

        val lessons = rawPairs.map { (roman, rawText) ->
            val b = bells[roman]

            // Время пары из таблицы звонков
            val tStart = b?.getOrNull(0) ?: ""
            val tEnd   = b?.getOrNull(1) ?: ""
            val bStart = b?.getOrNull(2)
            val bEnd   = b?.getOrNull(3)

            // Абсолютные минуты от полуночи — нужны для live статуса в Screen
            // Для «Окна» (tStart == "") ставим -1, чтобы не пересекаться с реальным временем
            val startMin = if (tStart.isNotEmpty()) toMin(tStart) else -1
            val endMin   = if (tStart.isNotEmpty()) toMin(bEnd ?: tEnd) else -1

            // Разбор текста ячейки
            val lines = rawText.lines()
                .map { it.trim() }
                .filter { it.isNotBlank() }

            val isEmpty = lines.isEmpty()

            val (subject, teacherRaw) = if (isEmpty) {
                "Окно" to null
            } else {
                splitSubjectTeacher(lines)
            }

            val (teacher, room) = if (teacherRaw != null) {
                parseTeacher(teacherRaw)
            } else {
                null to null
            }

            LessonEntry(
                num        = roman,
                timeStart  = tStart,
                timeEnd    = tEnd,
                breakStart = bStart,
                breakEnd   = bEnd,
                startMin   = startMin,
                endMin     = endMin,
                subject    = subject,
                teacher    = teacher,
                room       = room,
                isWindow   = isEmpty,
            )
        }

        val header = formatHeader(headerLine)
        return ScheduleDay(header = header, lessons = lessons, isToday = isToday)
    }

    private val PRACTICE_RE = Regex("""на практике\s*:\s*(.+)""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

    /**
     * Парсит список групп "на практике" из текста документа (обычно в самом
     * низу, после "Диспетчер ___"). Возвращает нормализованные имена групп.
     */
    fun detectPracticeGroups(data: ByteArray): Set<String> {
        val cells = getCells(data)
        for (cell in cells.asReversed()) {
            val m = PRACTICE_RE.find(cell) ?: continue
            return m.groupValues[1]
                .replace('\n', ',')
                .split(',')
                .map { it.trim() }
                // Отбрасываем явный мусор из футера (номер страницы и т.п.) —
                // настоящий шифр группы содержит хотя бы одну цифру И хотя бы
                // одну букву, а "PAGE 4" — это просто слово + число без дефиса.
                .filter { token ->
                    token.isNotBlank() &&
                        token.any { it.isDigit() } &&
                        token.any { it.isLetter() } &&
                        !token.contains(' ')
                }
                .map { normalize(it) }
                .toSet()
        }
        return emptySet()
    }

    /**
     * Полный разбор файла для конкретной группы: сначала проверяет, не на
     * практике ли группа, затем ищет её в обычной сетке расписания.
     */
    fun parseForGroup(data: ByteArray, group: String, fileName: String): ScheduleParseResult {
        val practiceGroups = detectPracticeGroups(data)
        if (normalize(group) in practiceGroups) {
            val cells = getCells(data)
            val headerLine = cells.firstOrNull { HDR_RE.containsMatchIn(it) }
                ?.lines()?.firstOrNull { HDR_RE.containsMatchIn(it) }
                ?.trim() ?: ""
            return ScheduleParseResult.OnPractice(formatHeader(headerLine))
        }

        val (pairs, headerLine) = parseDoc(data, group)
        val day = buildScheduleDay(pairs, headerLine, fileName)
        return if (day != null) ScheduleParseResult.Found(day) else ScheduleParseResult.NotFound
    }

    // ── helpers ───────────────────────────────────────────────────────────────

    // ВАЖНО: обычный \s в Kotlin/Java-регексах ловит только ASCII-пробелы
    // (' ', '\t', '\n' и т.п.) — НЕ ловит юникодные пробелы вроде
    // неразрывного (U+00A0). Word регулярно вставляет U+00A0 между
    // фамилией и инициалами ("Титова\u00A0М.В."), чтобы имя не рвалось
    // по строке при переносе — и это разный препод-составитель делает не
    // всегда одинаково день ото дня (нет строгого формата файла).
    // Без явного перечисления этих символов normalize("Титова М.В.") и
    // normalize("Титова\u00A0М.В.") дают РАЗНЫЕ строки → parseForTeacher
    // молча теряет пары этого преподавателя в конкретный день, без единой
    // ошибки в логах — только пустой список на экране.
    private val INVISIBLE_SPACES = Regex("[\\s\u00A0\u2007\u202F\u200B\u2060-]")

    private fun normalize(s: String) =
        s.trim().uppercase().replace(INVISIBLE_SPACES, "").replace(".", "")

    private fun looksLikeGroup(cell: String): Boolean {
        val line = cell.lines().firstOrNull { it.isNotBlank() }?.trim() ?: return false
        return GRP_RE.matches(line)
    }

    private fun bellsForFile(fileName: String): Map<String, List<String?>> {
        val upper = fileName.uppercase()
        return when {
            "ПОНЕДЕЛЬНИК" in upper -> BELLS_MON
            else                   -> BELLS_TUE   // Вт-Пт и Суббота — одно расписание
        }
    }

    private fun toMin(t: String): Int {
        val parts = t.split(':')
        if (parts.size < 2) return 0
        return parts[0].toIntOrNull()?.times(60)?.plus(parts[1].toIntOrNull() ?: 0) ?: 0
    }

    private fun checkIsToday(header: String): Boolean {
        val m = Regex("""(\d{2})\.(\d{2})\.(\d{4})""").find(header) ?: return false
        val d = m.groupValues[1].toInt()
        val mo = m.groupValues[2].toInt()
        val y  = m.groupValues[3].toInt()
        val now = currentLocalDateTime()
        return d == now.dayOfMonth && mo == now.monthNumber && y == now.year
    }

    /** Извлекает название предмета и строку преподавателя из строк ячейки */
    private fun splitSubjectTeacher(lines: List<String>): Pair<String, String?> {
        if (lines.size == 1) {
            // Захватываем ФИО + весь хвост строки (кабинет часто идёт слитно,
            // без пробела: "Титова М.В.к.22(2)")
            val m = Regex(
                """^(.+?)\s+([А-ЯЁ][а-яё]+(?:\s+[А-ЯЁ][а-яё]+)?\s+[А-ЯЁ]\.\s?[А-ЯЁ]\..*)$"""
            ).find(lines[0])
            if (m != null) return m.groupValues[1].trim() to m.groupValues[2].trim()
            return lines[0] to null
        }
        // Первая строка — предмет, остальные — преподаватель + кабинет
        return lines[0] to lines.drop(1).joinToString("\n")
    }

    /** Разбирает строку вида "Фамилия И.О..к.214(2)" или "Фамилия И.О.спортзал (к.2)" → (teacher, room) */
    private fun parseTeacher(raw: String): Pair<String?, String?> {
        // Склеиваем все непустые строки в одну — кабинет иногда переносится отдельно
        val line = raw.lines().map { it.trim() }.filter { it.isNotBlank() }.joinToString(" ")
        if (line.isBlank()) return null to null

        // Кабинет: "к.NNбукв?(корпус)?" в любом порядке, опционально в скобках
        val m = Regex("""\(?\s*к\.\s*(\d+[а-яa-zА-ЯA-Z]?)\s*(?:\((\d)\))?\s*\)?""", RegexOption.IGNORE_CASE)
            .find(line) ?: return line.trim() to null

        var teacher: String? = line.substring(0, m.range.first).trim()
        // Двойная точка на стыке "И.О." + "." — убираем только лишнюю
        if (teacher?.endsWith("..") == true) teacher = teacher?.dropLast(1)
        teacher = teacher?.trim()?.ifBlank { null }

        val num = m.groupValues[1]
        val korpus = m.groupValues.getOrNull(2)?.takeIf { it.isNotBlank() }
        val room = if (korpus != null) "к.$num($korpus)" else "к.$num"

        return teacher to room
    }

    private val WEEKDAYS = listOf(
        "понедельник", "вторник", "среда", "четверг", "пятница", "суббота", "воскресенье",
    )

    /** Форматирует строку заголовка в "Вторник · 16.06.2026" */
    private fun formatHeader(raw: String): String {
        if (raw.isBlank()) return raw
        val date = Regex("""(\d{2}\.\d{2}\.\d{4})""").find(raw)?.value

        // Ищем день недели как отдельное слово где угодно в строке (регистр любой)
        val dayWord = Regex("""[А-ЯЁа-яё]+""").findAll(raw)
            .map { it.value }
            .firstOrNull { it.lowercase() in WEEKDAYS }
            ?.lowercase()
            ?.replaceFirstChar { it.uppercaseChar() }

        return when {
            dayWord != null && date != null -> "$dayWord · $date"
            date != null                    -> date
            else                            -> raw.trim()
        }
    }

    /** Список групп, найденных в файле (для отладки / будущего выбора группы) */
    fun detectGroups(data: ByteArray): List<String> {
        val seen = linkedSetOf<String>()
        for (cell in getCells(data)) {
            cell.lines().forEach { line ->
                val t = line.trim()
                if (GRP_RE.matches(t)) seen += t
            }
        }
        return seen.sorted()
    }

    // ══════════════════════════════════════════════════════════════════════════
    //  Расписание ПРЕПОДАВАТЕЛЯ — та же сетка, но проходим ВСЕ колонки-группы
    //  сразу, а не одну выбранную. detectGroups()/parseDoc() работали "дай мне
    //  колонку такой-то группы"; тут наоборот — "пройди по всем колонкам и
    //  запомни, в какой группе что стоит".
    // ══════════════════════════════════════════════════════════════════════════

    /** (группа, номер пары "I".."VI", сырой текст ячейки) для одного блока сетки. */
    private data class BlockEntries(
        val headerLine: String,
        val entries: List<Triple<String, String, String>>,
    )

    /**
     * Разбирает один блок [blockStart, blockEnd) сетки расписания, собирая
     * данные ПО ВСЕМ группам сразу (в отличие от parseDoc(), который ищет
     * только одну колонку). Логика поиска строки групп и офсета колонки
     * та же самая, просто применяется в цикле по каждой найденной группе.
     */
    private fun parseBlockAllGroups(cells: List<String>, blockStart: Int, blockEnd: Int): BlockEntries? {
        var groupRowStart = blockStart + 1
        while (groupRowStart < blockEnd && !looksLikeGroup(cells[groupRowStart])) groupRowStart++
        if (groupRowStart >= blockEnd) return null

        var groupRowEnd = groupRowStart
        while (groupRowEnd < blockEnd && looksLikeGroup(cells[groupRowEnd])) groupRowEnd++

        val headerLine = cells[blockStart]
            .lines()
            .firstOrNull { HDR_RE.containsMatchIn(it) }
            ?.trim()
            ?: cells[blockStart].lines().firstOrNull { it.isNotBlank() }?.trim()
            ?: ""

        val groupCols = (groupRowStart until groupRowEnd).toList()

        val entries = mutableListOf<Triple<String, String, String>>()
        val seenRoman = mutableSetOf<String>()
        var ri = groupRowEnd
        while (ri < blockEnd) {
            val cell = cells[ri].trim()
            if (cell in ROMAN && cell !in seenRoman) {
                seenRoman += cell
                for (colIdx in groupCols) {
                    val groupName = cells[colIdx].trim()
                    // Тот же офсет, что и в parseDoc(): между строкой "I/II/…" и
                    // строкой групп есть техническая ячейка-разделитель.
                    val offset = (colIdx - groupRowStart) + 1
                    val lessonIdx = ri + offset
                    val lessonText = if (lessonIdx < blockEnd) cells[lessonIdx].trim() else ""
                    if (lessonText.isNotBlank()) {
                        entries += Triple(groupName, cell, lessonText)
                    }
                }
            }
            ri++
        }
        return if (entries.isNotEmpty()) BlockEntries(headerLine, entries) else null
    }

    /** Находит ВСЕ блоки "Расписание занятий" в файле и собирает данные по всем
     *  группам сразу — не только из первого. Раньше здесь стоял `?.let { return it }`,
     *  который возвращался при первом же успешно распарсенном блоке: для дня с
     *  десятками групп это самая первая табличная секция файла (несколько групп),
     *  а весь остаток дня (остальные блоки/страницы) молча пропадал — отсюда
     *  "Найдено 3 преподавателей" вместо реальных 20-30 за весь день.
     */
    private fun parseAllBlocks(data: ByteArray): BlockEntries? {
        val cells = getCells(data)
        if (cells.isEmpty()) return null

        val hdrIndices = cells.indices.filter { HDR_RE.containsMatchIn(cells[it]) }
        if (hdrIndices.isEmpty()) return null

        val boundaries = hdrIndices + listOf(cells.size)
        var headerLine = ""
        val allEntries = mutableListOf<Triple<String, String, String>>()

        for (bi in 0 until boundaries.size - 1) {
            val block = parseBlockAllGroups(cells, boundaries[bi], boundaries[bi + 1]) ?: continue
            if (headerLine.isBlank()) headerLine = block.headerLine
            allEntries += block.entries
        }

        return if (allEntries.isNotEmpty()) BlockEntries(headerLine, allEntries) else null
    }


    /** Разбирает текст ячейки на (предмет, преподаватель, кабинет) — общий кусок для группы/учителя. */
    private fun splitCell(cellText: String): Triple<String, String?, String?> {
        val lines = cellText.lines().map { it.trim() }.filter { it.isNotBlank() }
        if (lines.isEmpty()) return Triple("Окно", null, null)
        val (subject, teacherRaw) = splitSubjectTeacher(lines)
        val (teacher, room) = if (teacherRaw != null) parseTeacher(teacherRaw) else null to null
        return Triple(subject, teacher, room)
    }

    /**
     * Список преподавателей, найденных в файле (для пикера, аналог detectGroups()).
     * Дедупликация по normalize(), а не по точному тексту: в отличие от кода
     * группы (строгий GRP_RE), ФИО достаётся менее строгим регэкспом, и в
     * разных ячейках у одного и того же человека пробелы/точки могут чуть
     * отличаться — не хотим показывать его в списке дважды.
     */
    fun detectTeachers(data: ByteArray): List<String> {
        val block = parseAllBlocks(data) ?: return emptyList()
        val byNorm = linkedMapOf<String, String>() // normalize() → первый встреченный "красивый" вариант написания
        for ((_, _, cellText) in block.entries) {
            val (_, teacher, _) = splitCell(cellText)
            if (teacher.isNullOrBlank()) continue
            val normalized = normalize(teacher)
            if (normalized !in byNorm) byNorm[normalized] = teacher
        }
        return byNorm.values.sorted()
    }

    /**
     * Полный разбор файла для конкретного преподавателя: проходит по всем
     * группам за день и собирает пары, где встречается этот преподаватель.
     */
    fun parseForTeacher(data: ByteArray, teacherName: String, fileName: String): TeacherParseResult {
        val block = parseAllBlocks(data) ?: return TeacherParseResult.NotFound
        val normTeacher = normalize(teacherName)

        val bells   = bellsForFile(fileName)
        val isToday = checkIsToday(block.headerLine)

        val lessons = mutableListOf<TeacherLessonEntry>()
        for ((group, roman, cellText) in block.entries) {
            val (subject, teacher, room) = splitCell(cellText)
            if (teacher.isNullOrBlank() || normalize(teacher) != normTeacher) continue

            val b      = bells[roman]
            val tStart = b?.getOrNull(0) ?: ""
            val tEnd   = b?.getOrNull(1) ?: ""
            val bStart = b?.getOrNull(2)
            val bEnd   = b?.getOrNull(3)
            val startMin = if (tStart.isNotEmpty()) toMin(tStart) else -1
            val endMin   = if (tStart.isNotEmpty()) toMin(bEnd ?: tEnd) else -1

            lessons += TeacherLessonEntry(
                num        = roman,
                timeStart  = tStart,
                timeEnd    = tEnd,
                breakStart = bStart,
                breakEnd   = bEnd,
                startMin   = startMin,
                endMin     = endMin,
                group      = group,
                subject    = subject,
                room       = room,
            )
        }

        if (lessons.isEmpty()) return TeacherParseResult.NotFound

        // Сортируем по порядку пар I..VI (в сетке они и так по порядку, но
        // группы добавлялись во внутреннем цикле — на всякий случай фиксируем).
        val order = ROMAN.toList()
        val sorted = lessons.sortedBy { order.indexOf(it.num).let { i -> if (i < 0) 999 else i } }

        return TeacherParseResult.Found(
            TeacherDay(
                header  = formatHeader(block.headerLine),
                lessons = sorted,
                isToday = isToday,
            )
        )
    }
}
