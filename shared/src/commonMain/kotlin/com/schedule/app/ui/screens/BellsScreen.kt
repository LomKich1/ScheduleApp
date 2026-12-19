package com.schedule.app.ui.screens

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
// Примечание: animateColorAsState/spring сохранены для BellDayTabs (анимация при тапе по табу).
// В BellCard используются статические цвета — они не меняются в рантайме,
// а animateColorAsState там создавал 24 лишних Animatable при каждом входе на экран.
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.font.FontWeight
import org.jetbrains.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.schedule.app.data.prefs.AppPrefs
import com.schedule.app.data.model.BellSlot
import com.schedule.app.data.model.BellVariant
import com.schedule.app.data.model.BellsTable
import com.schedule.app.data.model.bellMinutes
import androidx.lifecycle.viewmodel.compose.viewModel
import com.schedule.app.ui.components.CascadeEdge
import com.schedule.app.ui.components.CascadeEntranceItem
import com.schedule.app.ui.components.GroupedListGap
import com.schedule.app.ui.components.groupedListShape
import com.schedule.app.ui.theme.AppTheme
import com.schedule.app.ui.theme.LocalAppColors
import com.schedule.app.ui.theme.ThemePreset
import kotlinx.coroutines.delay
import com.schedule.app.util.currentLocalDateTime
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import androidx.compose.foundation.interaction.MutableInteractionSource
import com.schedule.app.ui.components.StaggeredSwapItem
import com.schedule.app.ui.theme.AppRadius

// ══════════════════════════════════════════════════════════════════════════════
//  BellsScreen — живое расписание звонков
//
//  Варианты расписания (у СаМеК «Пн» и «Вт–Сб», у остальных колледжей — как
//  на их сайте, например «Пн–Пт» и «Сб») переключаются табами; набор берётся
//  из BellsViewModel. Автоматически открывается вариант текущего дня. Тик каждые 30 с обновляет
//  статус текущей/следующей пары без пересоздания экрана.
// ══════════════════════════════════════════════════════════════════════════════

// ─── BellsScreen ─────────────────────────────────────────────────────────────

@Composable
fun BellsScreen(
    entranceTrigger: Int = 0,
    vm: BellsViewModel = viewModel { BellsViewModel() },
) {
    val table by vm.table.collectAsState()
    val syncing by vm.syncing.collectAsState()
    BellsContent(table = table, syncing = syncing, entranceTrigger = entranceTrigger)
}

@Composable
private fun BellsContent(
    table: BellsTable,
    syncing: Boolean,
    entranceTrigger: Int,
) {
    val c = LocalAppColors.current

    // Живой тик каждые 30 с — обновляет текущее время и статус пары
    var tick by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000L)
            tick++
        }
    }

    val now          = remember(tick) { currentLocalDateTime() }
    val nowMin       = now.hour * 60 + now.minute
    val todayIso     = now.dayOfWeek.ordinal + 1            // ISO-8601: пн = 1
    val todayVariant = table.variantFor(todayIso)
    val timeStr      = remember(tick) {
        "${now.hour.toString().padStart(2, '0')}:${now.minute.toString().padStart(2, '0')}"
    }

    // Выбор пользователя храним по подписи, а не по объекту: после синхронизации
    // таблица пересоздаётся, и выбранный таб не должен «слетать». Пока ничего не
    // выбрано (или такого варианта больше нет) — показываем вариант сегодняшнего дня.
    var selectedLabel by remember { mutableStateOf<String?>(null) }
    val selected = table.variants.firstOrNull { it.label == selectedLabel } ?: todayVariant

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(c.bg),
    ) {
        // Шапка ("Расписание звонков") переехала на уровень AppScaffold в
        // единый AppHeader (заголовок теперь просто "Звонки", с
        // flip-переходом при переключении вкладок). Живое время раньше было
        // подписью под тем заголовком — теперь просто отдельная строка тут,
        // тем же приёмом, что и TodayDateLine на главном экране.
        LiveTimeLine(timeStr = timeStr)

        Spacer(Modifier.height(14.dp))

        // ── Переключатель вариантов (если он у колледжа один — прячем) ─────
        if (table.variants.size > 1) {
            BellDayTabs(
                variants     = table.variants,
                selected     = selected,
                todayVariant = todayVariant,
                onSelect     = { selectedLabel = it.label },
            )
            Spacer(Modifier.height(12.dp))
        }

        // ── Метка секции + откуда взято время ─────────────────────────────
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Пары и перемены",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f),
            )
            val sourceNote = when {
                syncing      -> "обновляю…"
                table.synced -> "с сайта колледжа"
                else         -> ""
            }
            if (sourceNote.isNotEmpty()) {
                Text(
                    text = sourceNote,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // ── Список пар ────────────────────────────────────────────────────
        val periods = selected.slots
        val entranceEnabled by AppPrefs.listEntranceAnim.collectAsState()

        LazyColumn(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(GroupedListGap),
        ) {
            itemsIndexed(periods, key = { index, _ -> index }) { index, _ ->
                CascadeEntranceItem(
                    index      = index,
                    triggerKey = entranceTrigger,
                    enabled    = entranceEnabled,
                    edge       = CascadeEdge.RIGHT,
                ) {
                    StaggeredSwapItem(
                        index       = index,
                        targetState = selected,
                        enabled     = entranceEnabled,
                    ) { variant ->
                        // При перелистывании между вариантами разной длины (6 и 7 пар)
                        // в уходящем варианте такого индекса может не быть.
                        val period = variant.slots.getOrNull(index)
                        if (period != null) {
                            val isLive = variant.label == todayVariant.label
                            val isNow  = isLive && nowMin in bellMinutes(period.totalStart)..bellMinutes(period.totalEnd)
                            val isNext = isLive && !isNow && bellMinutes(period.totalStart) - nowMin in 1..30
                            BellCard(
                                period = period,
                                isNow = isNow,
                                isNext = isNext,
                                shape = groupedListShape(index, periods.size),
                            )
                        }
                    }
                }
            }

            // Небольшой нижний отступ под последней карточкой
            item { Spacer(Modifier.height(12.dp)) }
        }
    }
}

// ─── Живое время ──────────────────────────────────────────────────────────────
// Раньше было подписью под заголовком BellsHeader — теперь заголовка тут
// больше нет (он один общий, в AppHeader), а время осталось отдельной
// строкой, тем же стилем, что и TodayDateLine на главном экране.

@Composable
private fun LiveTimeLine(timeStr: String) {
    Text(
        text = "сейчас $timeStr",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp),
    )
}

// ─── Переключатель расписания (Material 3 SegmentedButton) ───────────────────
// Вариант сегодняшнего дня помечается точкой "•" в подписи, даже когда он не выбран.

@Composable
private fun BellDayTabs(
    variants: List<BellVariant>,
    selected: BellVariant,
    todayVariant: BellVariant,
    onSelect: (BellVariant) -> Unit,
) {
    SingleChoiceSegmentedButtonRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
    ) {
        variants.forEachIndexed { index, variant ->
            SegmentedButton(
                selected = variant.label == selected.label,
                onClick = { onSelect(variant) },
                shape = SegmentedButtonDefaults.itemShape(index = index, count = variants.size),
            ) {
                Text(if (variant.label == todayVariant.label) "${variant.label} •" else variant.label)
            }
        }
    }
}

// ─── Карточка пары ───────────────────────────────────────────────────────────

@Composable
private fun BellCard(
    period: BellSlot,
    isNow: Boolean,
    isNext: Boolean,
    shape: Shape,
) {
    val scheme = MaterialTheme.colorScheme

    // Статические цвета — без animateColorAsState: isNow/isNext меняются раз
    // в 30 с (тик), анимация тут не нужна и только тормозит первую композицию.
    //  сейчас    → primaryContainer
    //  следующая → tertiaryContainer
    //  остальное → surfaceContainer
    val containerColor = when {
        isNow  -> scheme.primaryContainer
        isNext -> scheme.tertiaryContainer
        else   -> scheme.surfaceContainer
    }
    val contentColor = when {
        isNow  -> scheme.onPrimaryContainer
        isNext -> scheme.onTertiaryContainer
        else   -> scheme.onSurface
    }
    val badgeBg = if (isNow) scheme.primary else scheme.tertiary
    val badgeFg = if (isNow) scheme.onPrimary else scheme.onTertiary

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = shape,
        colors = CardDefaults.cardColors(
            containerColor = containerColor,
            contentColor = contentColor,
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // Номер пары
            Surface(
                shape = CircleShape,
                color = if (isNow || isNext) badgeBg else scheme.secondaryContainer,
                modifier = Modifier.size(40.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = period.roman,
                        style = MaterialTheme.typography.labelLarge,
                        color = if (isNow || isNext) badgeFg else scheme.onSecondaryContainer,
                    )
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "${period.totalStart} — ${period.totalEnd}",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f),
                    )
                    if (isNow || isNext) {
                        Surface(shape = CircleShape, color = badgeBg) {
                            Text(
                                text = if (isNow) "Сейчас" else "Следующая",
                                style = MaterialTheme.typography.labelMedium,
                                color = badgeFg,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    }
                }

                if (period.hasBreak) {
                    Text(
                        text = buildString {
                            append("${period.start1}–${period.end1}")
                            append("  ·  перем. ${period.breakMin} мин")
                            append("  ·  ${period.start2}–${period.end2}")
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = contentColor.copy(alpha = 0.75f),
                    )
                    Text(
                        text = "итого ${period.durationMin} мин",
                        style = MaterialTheme.typography.bodySmall,
                        color = contentColor.copy(alpha = 0.6f),
                    )
                } else {
                    Text(
                        text = "${period.durationMin} мин",
                        style = MaterialTheme.typography.bodySmall,
                        color = contentColor.copy(alpha = 0.75f),
                    )
                }
            }
        }
    }
}

// ─── Preview ────────────────────────────────────────────────────────────────

@Preview
@Composable
private fun PreviewBellsDark() = AppTheme(ThemePreset.DARK) {
    BellsContent(table = BellsTable.camek(), syncing = false, entranceTrigger = 0)
}

@Preview
@Composable
private fun PreviewBellsAmoled() = AppTheme(ThemePreset.AMOLED) {
    BellsContent(table = BellsTable.camek(), syncing = false, entranceTrigger = 0)
}
