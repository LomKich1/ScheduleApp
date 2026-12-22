package com.schedule.app.ui.components

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.School
import androidx.compose.material.icons.outlined.SettingsInputAntenna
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
import androidx.compose.ui.draw.clip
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.schedule.app.data.model.College
import com.schedule.app.data.prefs.AppPrefs
import com.schedule.app.util.BackHandler
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.min
import kotlin.math.roundToInt

// ─── Меню выбора колледжа: «контейнерный переход» из иконки в шапке ──────────
//
// Тап по иконке колледжа (слева сверху): иконка увеличивается и уезжает в
// центр, а из неё, как из зерна, раскрывается мини-окно (по духу — окно
// «Авторы») со списком колледжей. Закрытие — та же анимация в обратную сторону.
//
// Как устроено:
//  • Вся анимация — ОДИН прогресс [CollegeSwitcherState.progress] (0 = иконка в
//    шапке, 1 = окно открыто). Он идёт по кривой Безье (tween + cubic-bezier),
//    а НЕ по пружине: перелёта за 1 нет, поэтому форма окна всегда помещается
//    в свой слой (раньше при перелёте скругление вылезало за слой и углы
//    обрезались «острыми гранями»).
//  • Позиции и размеры НЕ округляются до целых пикселей: окно и иконка
//    сдвигаются через translation/scale слоя в float. Иконка измеряется один
//    раз в целевом размере и масштабируется, а не перемеряется на каждом кадре.
//  • Траектория — с небольшой дугой: по X окно «убегает» вперёд, по Y отстаёт
//    (как в Material container transform), поэтому иконка летит по кривой, а
//    не по прямой.
//  • Прогресс читается только в layout/graphicsLayer-лямбдах, поэтому за время
//    анимации нет ни одной рекомпозиции — только перерасчёт layout и draw.
//  • Окно (sheet) ВСЕГДА измеряется в целевом размере (текст не переносится
//    заново по ходу анимации), а видимая часть — скруглённый прямоугольник,
//    который растёт от границ иконки до целевого размера ([RevealShape]).
//  • Иконка — отдельный элемент поверх окна: её центр и размер интерполируются
//    от шапки к «шапке окна», поэтому видно, что это ТА ЖЕ иконка.
//  • Настоящая иконка в шапке на время анимации прозрачна (alpha 0), чтобы не
//    двоилась с летящей.

private val ICON_TARGET_SIZE = 72.dp
private val ICON_TOP_PAD = 28.dp
// Геометрия окна — общая с меню недель (см. WeekMenu.kt): оба меню открываются в одном
// и том же прямоугольнике, поэтому числа лежат здесь, а не в каждом файле своё.
internal val ContainerSheetMaxWidth = 380.dp
internal val ContainerSheetMargin = 24.dp
internal val ContainerSheetCorner = 28.dp
/** Доля свободной высоты над окном: 0 — прижато к верху, 0.5 — ровно по центру. */
internal const val ContainerSheetTopBias = 0.46f
private val ANCHOR_CORNER = 8.dp

// Длительность, кривые и дуга траектории анимации меню — главное, что нужно менять,
// если она кажется быстрой/резкой. (Экран дня въезжает по своим параметрам — см.
// ScreenPush.kt: у него не «раскрытие из иконки», а слайд справа.)
internal const val ContainerOpenMs = 720
internal const val ContainerCloseMs = 440
internal val ContainerOpenEasing: Easing = FastOutExtraSlowInEasing        // «extra slow» хвост, как в приложениях Google
internal val ContainerCloseEasing: Easing = CubicBezierEasing(0.4f, 0f, 0.2f, 1f) // стандартная симметричная: мягкая посадка

// Насколько траектория изогнута (0 — прямая, 1 — сильная дуга).
internal const val ContainerArc = 0.55f

/**
 * Android `fast_out_extra_slow_in` (он же M3 «emphasized»): два кубических
 * Безье — резкий старт до ~40% пути за первые ~17% времени, а дальше очень
 * долгое, мягкое затухание. Хвост заметно плавнее обычных cubic-bezier:
 * в последние 20% времени проходит ~0.5% пути (у (0.2, 0, 0, 1) — ~1.5%),
 * поэтому нет ощущения «доезжает и останавливается».
 *
 * Путь: M 0,0  C 0.05,0  0.133333,0.06  0.166666,0.4
 *               C 0.208333,0.82  0.25,1  1,1
 */
internal object FastOutExtraSlowInEasing : Easing {
    override fun transform(fraction: Float): Float {
        if (fraction <= 0f) return 0f
        if (fraction >= 1f) return 1f
        return if (fraction < 0.166666f) {
            bezierY(fraction, 0f, 0.05f, 0.133333f, 0.166666f, 0f, 0f, 0.06f, 0.4f)
        } else {
            bezierY(fraction, 0.166666f, 0.208333f, 0.25f, 1f, 0.4f, 0.82f, 1f, 1f)
        }
    }

    /** Находит t, при котором x(t) == [x], и возвращает y(t) (бисекция, 24 шага ≈ точность 6e-8). */
    private fun bezierY(
        x: Float,
        x0: Float, x1: Float, x2: Float, x3: Float,
        y0: Float, y1: Float, y2: Float, y3: Float,
    ): Float {
        var lo = 0f
        var hi = 1f
        repeat(24) {
            val mid = (lo + hi) / 2f
            if (cubic(mid, x0, x1, x2, x3) < x) lo = mid else hi = mid
        }
        return cubic((lo + hi) / 2f, y0, y1, y2, y3)
    }

    private fun cubic(t: Float, a: Float, b: Float, c: Float, d: Float): Float {
        val u = 1f - t
        return u * u * u * a + 3f * u * u * t * b + 3f * u * t * t * c + t * t * t * d
    }
}

fun College.icon(): ImageVector = when (this) {
    College.CAMEK -> CamekIcon
    College.SSEU -> Icons.Outlined.School   // временно, пока нет логотипа СГЭУ
    College.PSUTI -> Icons.Outlined.SettingsInputAntenna   // временно, пока нет логотипа ПГУТИ
}

@Stable
class CollegeSwitcherState {
    /** 0 — иконка в шапке, 1 — окно открыто. Всегда в [0, 1]. */
    val progress = Animatable(0f)

    /** Границы иконки в шапке в координатах окна; обновляются самой иконкой. */
    var anchor by mutableStateOf<Rect?>(null)

    /** Окно «хочет» быть открытым (false с момента начала закрытия). */
    var open by mutableStateOf(false)

    /** Оверлей вообще нужно держать в композиции (открыто или ещё закрывается). */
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

// ─── Иконка колледжа в шапке ─────────────────────────────────────────────────

/**
 * Иконка колледжа 24dp. Область нажатия — 48dp (увеличена вправо и по
 * вертикали), визуально иконка остаётся на прежнем месте: вызывающий должен
 * сдвинуть блок на -12dp и компенсировать это у соседнего текста (см. AppHeader).
 */
@Composable
fun CollegeHeaderIcon(state: CollegeSwitcherState, modifier: Modifier = Modifier) {
    val college by AppPrefs.college.collectAsState()
    val scope = rememberCoroutineScope()
    val interaction = remember { MutableInteractionSource() }
    val press = rememberPressProgress(interaction)

    Box(
        modifier = modifier
            .size(48.dp)
            .clickable(
                interactionSource = interaction,
                indication = null,
            ) { scope.launch { state.show() } },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(24.dp)
                .onGloballyPositioned { state.anchor = it.boundsInWindow() }
                // Пока оверлей рисует «летящую» копию — настоящая прозрачна.
                .graphicsLayer { alpha = if (state.visible) 0f else 1f }
                .pressSquish(press, pressedScale = 0.82f),
        ) {
            Crossfade(targetState = college, label = "headerCollegeIcon") { c ->
                Icon(
                    imageVector = c.icon(),
                    contentDescription = "Выбрать колледж",
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}

// ─── Оверлей ─────────────────────────────────────────────────────────────────

/** Кладётся ПОСЛЕДНИМ ребёнком корневого Box в AppScaffold — поверх всего. */
@Composable
fun CollegeSwitcherOverlay(state: CollegeSwitcherState) {
    if (state.visible) CollegeSwitcherContent(state)
}

@Composable
private fun CollegeSwitcherContent(state: CollegeSwitcherState) {
    val scheme = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val college by AppPrefs.college.collectAsState()
    var rootOffset by remember { mutableStateOf(Offset.Zero) }

    BackHandler(enabled = state.open) { scope.launch { state.hide() } }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onGloballyPositioned { rootOffset = it.positionInWindow() },
    ) {
        // Скрим: темнеет вместе с раскрытием; тап мимо окна закрывает меню.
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
                // child 0 — окно (всегда целевого размера, видимая часть вырезается)
                CollegeSheet(
                    state = state,
                    selected = college,
                    onPick = { picked ->
                        AppPrefs.setCollege(picked)
                        scope.launch {
                            delay(260)          // дать увидеть галочку и смену иконки
                            state.hide()
                        }
                    },
                )
                // child 1 — «летящая» иконка
                Crossfade(targetState = college, label = "flyingCollegeIcon") { c ->
                    Icon(
                        imageVector = c.icon(),
                        contentDescription = null,
                        tint = scheme.onSurface,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            },
        ) { measurables, constraints ->
            val p = state.progress.value.coerceIn(0f, 1f)
            val anchor = (state.anchor ?: Rect.Zero).translate(-rootOffset)

            val maxW = constraints.maxWidth
            val maxH = constraints.maxHeight
            val margin = ContainerSheetMargin.roundToPx()
            val targetW = min(maxW - 2 * margin, ContainerSheetMaxWidth.roundToPx()).coerceAtLeast(0)

            val sheet = measurables[0].measure(
                Constraints(
                    minWidth = targetW, maxWidth = targetW,
                    minHeight = 0, maxHeight = (maxH - 2 * margin).coerceAtLeast(0),
                )
            )
            val targetH = sheet.height

            // Иконка измеряется ОДИН раз в целевом размере; дальше только scale слоя.
            val iconBase = ICON_TARGET_SIZE.roundToPx()
            val icon = measurables[1].measure(Constraints.fixed(iconBase, iconBase))

            // Дуга: X опережает прогресс (ease-out), Y отстаёт (ease-in).
            val px = lerp(p, 1f - (1f - p) * (1f - p), ContainerArc)
            val py = lerp(p, p * p, ContainerArc)

            // Всё в float — без округления до пикселей.
            val left = lerp(anchor.left, (maxW - targetW) / 2f, px)
            val top = lerp(anchor.top, (maxH - targetH) * ContainerSheetTopBias, py)
            val w = lerp(anchor.width, targetW.toFloat(), p).coerceAtLeast(1f)
            val h = lerp(anchor.height, targetH.toFloat(), p).coerceAtLeast(1f)
            val radius = lerp(ANCHOR_CORNER.toPx(), ContainerSheetCorner.toPx(), p)
            val shadow = 18.dp.toPx() * p

            val iconTarget = ICON_TARGET_SIZE.toPx()
            val iconSize = lerp(min(anchor.width, anchor.height), iconTarget, p)
            val iconScale = iconSize / iconBase
            val iconCx = left + w / 2f
            val iconCy = top + lerp(anchor.height / 2f, ICON_TOP_PAD.toPx() + iconTarget / 2f, py)

            layout(maxW, maxH) {
                sheet.placeWithLayer(0, 0) {
                    translationX = left
                    translationY = top
                    clip = true
                    shape = RevealShape(w, h, radius)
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
private class RevealShape(
    private val width: Float,
    private val height: Float,
    private val radius: Float,
) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        Outline.Rounded(RoundRect(0f, 0f, width, height, CornerRadius(radius)))
}

// ─── Содержимое окна ─────────────────────────────────────────────────────────

/**
 * Невидимая копия окна меню — только чтобы измерить её высоту: меню недель берёт
 * ровно такую же (см. WeekMenu.kt). Никогда не размещается и не рисуется.
 */
@Composable
internal fun CollegeSheetForMeasure() {
    CollegeSheet(state = remember { CollegeSwitcherState() }, selected = College.CAMEK, onPick = {})
}

@Composable
private fun CollegeSheet(
    state: CollegeSwitcherState,
    selected: College,
    onPick: (College) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(scheme.surfaceContainerHigh)
            // Тап по окну не должен закрывать меню (скрим лежит под ним).
            .pointerInput(Unit) { detectTapGestures { } },
    ) {
        // Место под летящую иконку.
        Spacer(Modifier.height(ICON_TOP_PAD + ICON_TARGET_SIZE + 12.dp))

        Column(
            modifier = Modifier
                .fillMaxWidth()
                // Текст проявляется только когда окно уже заметно выросло и
                // гаснет сразу при закрытии — иначе он «ползёт» вместе с рамкой.
                .graphicsLayer { alpha = ((state.progress.value - 0.6f) / 0.35f).coerceIn(0f, 1f) }
                .padding(start = 16.dp, end = 16.dp, bottom = 20.dp),
        ) {
            Text(
                text = "Выберите колледж",
                style = MaterialTheme.typography.headlineSmall,
                color = scheme.onSurface,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "Расписание переключится сразу",
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(16.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                College.entries.forEach { item ->
                    CollegeRow(item = item, selected = item == selected) { onPick(item) }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CollegeRow(item: College, selected: Boolean, onClick: () -> Unit) {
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
            Box(
                modifier = Modifier.size(44.dp).clip(CircleShape)
                    .background(if (selected) scheme.primary else scheme.secondaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = item.icon(),
                    contentDescription = null,
                    tint = if (selected) scheme.onPrimary else scheme.onSecondaryContainer,
                    modifier = Modifier.size(24.dp),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium,
                    color = if (selected) scheme.onPrimaryContainer else scheme.onSurface,
                )
                Text(
                    text = item.subtitle,
                    style = MaterialTheme.typography.bodySmall,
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
