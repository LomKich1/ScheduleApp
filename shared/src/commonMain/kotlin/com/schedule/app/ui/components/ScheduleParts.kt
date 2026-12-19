package com.schedule.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.EventAvailable
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.WifiOff
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

// ─── Общие M3-детали экранов расписания (ученики / преподаватели) ─────────────
// Раньше каждая деталь была скопирована в ScheduleScreen и TeacherScheduleScreen.

/** Заголовок секции над списком пар («Понедельник, 10 ноября» и т.п.). */
@Composable
fun ScheduleSectionHeader(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 32.dp, end = 16.dp, top = 16.dp, bottom = 8.dp),
    )
}

/** Бейдж «Сейчас» / «Следующая». */
@Composable
fun LessonStatusBadge(isNow: Boolean) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = CircleShape,
        color = if (isNow) scheme.primary else scheme.tertiary,
    ) {
        Text(
            text = if (isNow) "Сейчас" else "Следующая",
            style = MaterialTheme.typography.labelMedium,
            color = if (isNow) scheme.onPrimary else scheme.onTertiary,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
        )
    }
}

/** «Пар нет»: нейтральное состояние с иконкой и текстом, без кнопки «Повторить» — это не ошибка. */
@Composable
fun ScheduleEmptyState(
    title: String,
    message: String,
) {
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Surface(shape = CircleShape, color = scheme.secondaryContainer, modifier = Modifier.size(64.dp)) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Outlined.EventAvailable,
                    contentDescription = null,
                    tint = scheme.onSecondaryContainer,
                    modifier = Modifier.size(28.dp),
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, color = scheme.onSurface, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = scheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 12.dp),
        )
    }
}

/** Ошибка загрузки: иконка «нет сети», заголовок, текст и кнопка «Повторить». */
@Composable
fun ScheduleErrorState(
    title: String,
    message: String,
    onRetry: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Surface(shape = CircleShape, color = scheme.errorContainer, modifier = Modifier.size(64.dp)) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Outlined.WifiOff,
                    contentDescription = null,
                    tint = scheme.onErrorContainer,
                    modifier = Modifier.size(28.dp),
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, color = scheme.onSurface, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = scheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 12.dp),
        )
        Spacer(Modifier.height(24.dp))
        FilledTonalButton(onClick = onRetry) {
            Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Повторить")
        }
    }
}

/**
 * Время пары: «09:40–11:10». У пары без известного конца (экзамен на сайте ПГУТИ:
 * «начало в 09:40») — «начало в 09:40». [secondHalfEnd] — конец второй половины
 * (у СаМеК пара = две половины), если он есть, берётся вместо [end].
 */
fun lessonTimeText(start: String, end: String, secondHalfEnd: String? = null): String =
    if (end.isEmpty()) "начало в $start" else "$start–${secondHalfEnd ?: end}"

/**
 * Номер пары в круге — один и тот же на экране звонков и на экранах пар
 * (группы и преподавателя). Для текущей/следующей пары круг подсвечивается
 * цветом её бейджа. Размер фиксированный, поэтому у всех карточек круги встают
 * ровно в одну колонку.
 */
@Composable
fun PairNumberBadge(
    text: String,
    highlighted: Boolean,
    isNow: Boolean,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val bg = when {
        !highlighted -> scheme.secondaryContainer
        isNow        -> scheme.primary
        else         -> scheme.tertiary
    }
    val fg = when {
        !highlighted -> scheme.onSecondaryContainer
        isNow        -> scheme.onPrimary
        else         -> scheme.onTertiary
    }
    Surface(shape = CircleShape, color = bg, modifier = modifier.size(40.dp)) {
        Box(contentAlignment = Alignment.Center) {
            Text(text = text, style = MaterialTheme.typography.labelLarge, color = fg)
        }
    }
}
