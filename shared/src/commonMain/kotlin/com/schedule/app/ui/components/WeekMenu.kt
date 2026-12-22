package com.schedule.app.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Today
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.schedule.app.data.model.College
import com.schedule.app.data.model.WeekOption
import com.schedule.app.data.prefs.AppPrefs
import com.schedule.app.data.prefs.WeekSelection
import com.schedule.app.data.repository.ScheduleRepository
import com.schedule.app.util.BackHandler
import com.schedule.app.util.weekRangeLabel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.min

// ─── Меню недель: пилюля в шапке экрана файлов + панель, раскрывающаяся из неё ─
//
// Что видит пользователь
// ──────────────────────
//  • Пилюля в шапке (только на экране файлов): иконка календаря и стрелка. Если
//    выбрана НЕ обычная неделя — пилюля подсвечивается и пишет диапазон («7–13 дек»),
//    поэтому всегда видно, какую неделю смотришь.
//  • Тап — пилюля раскрывается в панель тем же «контейнерным переходом», что и
//    меню колледжей (те же длительности и кривые, см. CollegeSwitcher.kt).
//
// Как устроена панель (сверху вниз)
// ─────────────────────────────────
//  1. Шапка панели: летящая иконка календаря + заголовок «Неделя».
//  2. «Сегодня и далее» — отдельная крупная карточка, закреплена и не прокручивается.
//     Это обычный вид списка; одним тапом возвращает к нему из любой недели.
//  3. Подпись «Недели» и прокручиваемый список недель от старых к новым — как
//     календарная лента: прошлые сверху, будущие снизу. Строка: кружок с положением
//     относительно текущей недели (−2, −1, [сегодня], +1, +2), название («Эта неделя»,
//     «Через 2 недели») и диапазон дат; у выбранной — заливка и галочка. Панель
//     открывается уже прокрученной к выбранной (или к текущей) неделе, строкой выше
//     видна «прошлая» — чтобы было понятно, что список листается.
//  4. У СаМеК внизу сноска «Будущие недели недоступны»; в списке у них только те
//     недели, для которых на диске есть файлы.
//
// Почему экран файлов не ломается
// ───────────────────────────────
// Панель — оверлей поверх корня AppScaffold (как меню колледжей), в раскладке
// списка она не участвует. Выбор недели лишь пишет число в WeekSelection; список
// перезагружается FilesViewModel'ю.

private val SHEET_MAX_WIDTH = 360.dp
private val SHEET_MARGIN = 16.dp
private val SHEET_CORNER = 28.dp
private val SHEET_HEADER_HEIGHT = 56.dp
private const val SHEET_MAX_HEIGHT_FRACTION = 0.72f

private val PILL_HEIGHT = 40.dp
private val PILL_ICON = 20.dp
private val PILL_START_PAD = 14.dp
private val SHEET_ICON = 24.dp
private val SHEET_SIDE_PAD = 16.dp

// ─── Состояние ───────────────────────────────────────────────────────────────

@Stable
class WeekMenuState {
    /** 0 — пилюля в шапке, 1 — панель открыта. Всегда в [0, 1]. */
    val progress = Animatable(0f)

    /** Границы пилюли в координатах окна; обновляются самой пилюлей. */
    var anchor by mutableStateOf<Rect?>(null)

    /** Панель «хочет» быть открытой (false с момента начала закрытия). */
    var open by mutableStateOf(false)

    /** Оверлей нужно держать в композиции (открыто или ещё закрывается). */
    var visible by mutableStateOf(false)

    suspend fun show() {
        if (anchor == null) return
        visible = true
        open = true
        val left = 1f - progress.value
        progress.animateTo(1f, tween((ContainerOpenMs * left).toInt().coerceAtLeast(160), easing = ContainerOpenEasing))
    }

    suspend fun hide() {
        open = false
        progress.animateTo(0f, tween((ContainerCloseMs * progress.value).toInt().coerceAtLeast(160), easing = ContainerCloseEasing))
        if (!open) visible = false
    }
}

// ─── Пилюля в шапке ──────────────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WeekPill(state: WeekMenuState, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val week by WeekSelection.offset.collectAsState()
    val interaction = remember { MutableInteractionSource() }
    val press = rememberPressProgress(interaction)

    val chosen = week != null
    val bg by animateColorAsState(if (chosen) scheme.primaryContainer else scheme.surfaceContainerHigh, label = "weekPillBg")
    val fg by animateColorAsState(if (chosen) scheme.onPrimaryContainer else scheme.onSurfaceVariant, label = "weekPillFg")
    val label = week?.let { weekRangeLabel(it) }

    Surface(
        onClick = { scope.launch { state.show() } },
        interactionSource = interaction,
        shape = CircleShape,
        color = bg,
        contentColor = fg,
        modifier = modifier
            .height(PILL_HEIGHT)
            .onGloballyPositioned { state.anchor = it.boundsInWindow() }
            // Пока оверлей рисует «летящую» иконку — настоящая пилюля прозрачна.
            .graphicsLayer { alpha = if (state.visible) 0f else 1f }
            .pressSquish(press, pressedScale = 0.92f),
    ) {
        Row(
            modifier = Modifier.padding(start = PILL_START_PAD, end = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Outlined.CalendarMonth,
                contentDescription = "Выбрать неделю",
                modifier = Modifier.size(PILL_ICON),
            )
            // Подпись появляется/пропадает с анимацией размера: пилюля плавно растёт и сжимается.
            AnimatedContent(targetState = label, label = "weekPillLabel") { l ->
                if (l != null) {
                    Text(
                        text = l,
                        style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
            }
            Icon(
                imageVector = Icons.Outlined.ExpandMore,
                contentDescription = null,
                modifier = Modifier.padding(start = 4.dp).size(PILL_ICON),
            )
        }
    }
}

// ─── Оверлей ─────────────────────────────────────────────────────────────────

/** Кладётся в корневой Box AppScaffold поверх всего (рядом с меню колледжей). */
@Composable
fun WeekMenuOverlay(state: WeekMenuState) {
    if (state.visible) WeekMenuContent(state)
}

@Composable
private fun WeekMenuContent(state: WeekMenuState) {
    val scheme = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val college by AppPrefs.college.collectAsState()
    val selected by WeekSelection.offset.collectAsState()
    // Набор недель считаем один раз на открытие: у СаМеК он зависит от файлов на диске.
    val options = remember(college) { ScheduleRepository.weekOptions(college) }
    var rootOffset by remember { mutableStateOf(Offset.Zero) }

    BackHandler(enabled = state.open) { scope.launch { state.hide() } }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onGloballyPositioned { rootOffset = it.positionInWindow() },
    ) {
        // Скрим: темнеет вместе с раскрытием; тап мимо панели закрывает меню.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = state.progress.value.coerceIn(0f, 1f) }
                .background(Color.Black.copy(alpha = 0.42f))
                .pointerInput(Unit) { detectTapGestures { scope.launch { state.hide() } } },
        )

        if (state.anchor == null) return@Box

        Layout(
            modifier = Modifier.fillMaxSize(),
            content = {
                // child 0 — панель (всегда целевого размера, видимая часть вырезается)
                WeekSheet(
                    state = state,
                    options = options,
                    selected = selected,
                    college = college,
                    onPick = { offset ->
                        WeekSelection.select(offset)
                        scope.launch {
                            delay(220)          // дать увидеть галочку и подсветку пилюли
                            state.hide()
                        }
                    },
                )
                // child 1 — «летящая» иконка календаря
                Icon(
                    imageVector = Icons.Outlined.CalendarMonth,
                    contentDescription = null,
                    tint = scheme.onSurface,
                    modifier = Modifier.fillMaxSize(),
                )
            },
        ) { measurables, constraints ->
            val p = state.progress.value.coerceIn(0f, 1f)
            val anchor = (state.anchor ?: Rect.Zero).translate(-rootOffset)

            val maxW = constraints.maxWidth
            val maxH = constraints.maxHeight
            val margin = SHEET_MARGIN.roundToPx()
            val targetW = min(maxW - 2 * margin, SHEET_MAX_WIDTH.roundToPx()).coerceAtLeast(0)

            val sheet = measurables[0].measure(
                Constraints(
                    minWidth = targetW, maxWidth = targetW,
                    minHeight = 0, maxHeight = (maxH * SHEET_MAX_HEIGHT_FRACTION).toInt().coerceAtLeast(0),
                )
            )
            val targetH = sheet.height

            // Иконка измеряется ОДИН раз в целевом размере; дальше только scale слоя.
            val iconBase = SHEET_ICON.roundToPx()
            val icon = measurables[1].measure(Constraints.fixed(iconBase, iconBase))

            // Панель встаёт правым краем на правый край пилюли и верхом на её верх —
            // пилюля «превращается» в шапку панели. От краёв экрана держим отступ.
            val minLeft = margin.toFloat()
            val maxLeft = (maxW - margin - targetW).toFloat().coerceAtLeast(minLeft)
            val targetLeft = (anchor.right - targetW).coerceIn(minLeft, maxLeft)
            val targetTop = anchor.top
                .coerceAtMost((maxH - margin - targetH).toFloat())
                .coerceAtLeast(margin.toFloat())

            // Дуга: X опережает прогресс (ease-out), Y отстаёт (ease-in) — как у меню колледжей.
            val px = lerp(p, 1f - (1f - p) * (1f - p), ContainerArc)
            val py = lerp(p, p * p, ContainerArc)

            val left = lerp(anchor.left, targetLeft, px)
            val top = lerp(anchor.top, targetTop, py)
            val w = lerp(anchor.width, targetW.toFloat(), p).coerceAtLeast(1f)
            val h = lerp(anchor.height, targetH.toFloat(), p).coerceAtLeast(1f)
            val radius = lerp(anchor.height / 2f, SHEET_CORNER.toPx(), p)   // капсула → скруглённая панель
            val shadow = 18.dp.toPx() * p

            // Иконка: из своего места в пилюле — на своё место в шапке панели; всё
            // относительно растущей рамки, поэтому она не «вылетает» за неё.
            val iconSize = lerp(PILL_ICON.toPx(), SHEET_ICON.toPx(), p)
            val iconScale = iconSize / iconBase
            val iconOffX = lerp(PILL_START_PAD.toPx() + PILL_ICON.toPx() / 2f, SHEET_SIDE_PAD.toPx() + SHEET_ICON.toPx() / 2f, p)
            val iconOffY = lerp(anchor.height / 2f, SHEET_HEADER_HEIGHT.toPx() / 2f, py)
            val iconCx = left + iconOffX
            val iconCy = top + iconOffY

            layout(maxW, maxH) {
                sheet.placeWithLayer(0, 0) {
                    translationX = left
                    translationY = top
                    clip = true
                    shape = WeekRevealShape(w, h, radius)
                    shadowElevation = shadow
                }
                icon.placeWithLayer(0, 0, zIndex = 1f) {
                    transformOrigin = TransformOrigin(0.5f, 0.5f)
                    scaleX = iconScale
                    scaleY = iconScale
                    translationX = iconCx - iconBase / 2f
                    translationY = iconCy - iconBase / 2f
                }
            }
        }
    }
}

/** Скруглённый прямоугольник заданного размера в левом верхнем углу слоя. */
private class WeekRevealShape(
    private val width: Float,
    private val height: Float,
    private val radius: Float,
) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        Outline.Rounded(RoundRect(0f, 0f, width, height, CornerRadius(radius)))
}

// ─── Содержимое панели ───────────────────────────────────────────────────────

@Composable
private fun WeekSheet(
    state: WeekMenuState,
    options: List<WeekOption>,
    selected: Int?,
    college: College,
    onPick: (Int?) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme

    // Открываемся прокрученными к выбранной (или к текущей) неделе, на строку выше —
    // чтобы сверху виднелась предыдущая и было понятно, что список листается.
    val focusIndex = options.indexOfFirst { it.offset == (selected ?: 0) }.let { if (it < 0) 0 else it }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = (focusIndex - 1).coerceAtLeast(0))

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(scheme.surfaceContainerHigh)
            // Тап по панели не должен закрывать меню (скрим лежит под ней).
            .pointerInput(Unit) { detectTapGestures { } },
    ) {
        // Шапка: слева — место под летящую иконку, дальше заголовок.
        Box(modifier = Modifier.fillMaxWidth().height(SHEET_HEADER_HEIGHT)) {
            Text(
                text = "Неделя",
                style = MaterialTheme.typography.titleMedium,
                color = scheme.onSurface,
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = SHEET_SIDE_PAD + SHEET_ICON + 12.dp)
                    .graphicsLayer { alpha = ((state.progress.value - 0.5f) / 0.3f).coerceIn(0f, 1f) },
            )
        }

        // Всё остальное проявляется, когда панель уже заметно выросла, и гаснет
        // сразу при закрытии — иначе оно «ползёт» вместе с рамкой.
        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .graphicsLayer { alpha = ((state.progress.value - 0.6f) / 0.35f).coerceIn(0f, 1f) },
        ) {
            Box(modifier = Modifier.padding(horizontal = 12.dp)) {
                DefaultWeekRow(selected = selected == null) { onPick(null) }
            }

            Text(
                text = "Недели",
                style = MaterialTheme.typography.labelLarge,
                color = scheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 28.dp, top = 14.dp, bottom = 6.dp),
            )

            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f, fill = false),
                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(GroupedListGap),
            ) {
                itemsIndexed(options, key = { _, o -> o.offset }) { index, option ->
                    WeekRow(
                        option = option,
                        selected = option.offset == selected,
                        index = index,
                        count = options.size,
                    ) { onPick(option.offset) }
                }
                if (options.isEmpty()) {
                    item { Footnote("Нет доступных недель") }
                }
                if (college == College.CAMEK) {
                    item { Footnote("Будущие недели для СаМеК недоступны") }
                }
            }
        }
    }
}

@Composable
private fun Footnote(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 12.dp),
    )
}

/** Закреплённая карточка «Сегодня и далее» — обычный вид списка. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DefaultWeekRow(selected: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val press = rememberPressProgress(interaction)

    Surface(
        onClick = onClick,
        interactionSource = interaction,
        shape = MaterialTheme.shapes.large,
        color = if (selected) scheme.primaryContainer else scheme.surfaceContainerHighest,
        modifier = Modifier.fillMaxWidth().pressSquish(press),
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            WeekBadge(highlighted = selected, tone = BadgeTone.Now) {
                Icon(Icons.Outlined.Today, contentDescription = null, modifier = Modifier.size(22.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Сегодня и далее",
                    style = MaterialTheme.typography.titleMedium,
                    color = if (selected) scheme.onPrimaryContainer else scheme.onSurface,
                )
                Text(
                    text = "Обычный вид списка",
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (selected) scheme.onPrimaryContainer else scheme.onSurfaceVariant,
                )
            }
            if (selected) {
                Icon(
                    imageVector = Icons.Outlined.Check,
                    contentDescription = "Выбрано",
                    tint = scheme.onPrimaryContainer,
                )
            }
        }
    }
}

/** Строка недели в слитной группе — тот же стиль, что у карточек в списках. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WeekRow(
    option: WeekOption,
    selected: Boolean,
    index: Int,
    count: Int,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val press = rememberPressProgress(interaction)

    Surface(
        onClick = onClick,
        interactionSource = interaction,
        shape = groupedListShape(index, count, press.value),
        color = if (selected) scheme.primaryContainer else scheme.surfaceContainerHighest,
        modifier = Modifier.fillMaxWidth().pressSquish(press),
    ) {
        Row(
            modifier = Modifier.heightIn(min = 64.dp).padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            WeekBadge(
                highlighted = selected,
                tone = if (option.offset == 0) BadgeTone.Now else BadgeTone.Regular,
            ) {
                if (option.offset == 0) {
                    Icon(Icons.Outlined.Today, contentDescription = null, modifier = Modifier.size(22.dp))
                } else {
                    // Положение относительно текущей недели: −2, −1, +1, +2…
                    Text(
                        text = if (option.offset > 0) "+${option.offset}" else "−${-option.offset}",
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = option.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = if (selected) scheme.onPrimaryContainer else scheme.onSurface,
                )
                Text(
                    text = option.range,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (selected) scheme.onPrimaryContainer else scheme.onSurfaceVariant,
                )
            }
            if (selected) {
                Icon(
                    imageVector = Icons.Outlined.Check,
                    contentDescription = "Выбрано",
                    tint = scheme.onPrimaryContainer,
                )
            }
        }
    }
}

private enum class BadgeTone { Regular, Now }

/** Кружок слева: у выбранной недели — основной цвет, у «сегодня» — акцентный, у остальных — спокойный. */
@Composable
private fun WeekBadge(highlighted: Boolean, tone: BadgeTone, content: @Composable () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val bg = when {
        highlighted           -> scheme.primary
        tone == BadgeTone.Now -> scheme.tertiaryContainer
        else                  -> scheme.secondaryContainer
    }
    val fg = when {
        highlighted           -> scheme.onPrimary
        tone == BadgeTone.Now -> scheme.onTertiaryContainer
        else                  -> scheme.onSecondaryContainer
    }
    Surface(shape = CircleShape, color = bg, contentColor = fg, modifier = Modifier.size(40.dp)) {
        Box(contentAlignment = Alignment.Center) { content() }
    }
}
