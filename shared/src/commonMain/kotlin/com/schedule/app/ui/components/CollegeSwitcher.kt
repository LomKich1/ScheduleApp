package com.schedule.app.ui.components

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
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
//    шапке, 1 = окно открыто). Он живёт на пружине (с лёгким перелётом за 1 —
//    это и даёт «живое» расправление окна в духе M3 Expressive).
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
private val SHEET_MAX_WIDTH = 380.dp
private val SHEET_MARGIN = 24.dp
private val SHEET_CORNER = 28.dp
private val ANCHOR_CORNER = 8.dp

private val OpenSpec = spring<Float>(dampingRatio = 0.78f, stiffness = 340f)
private val CloseSpec = spring<Float>(dampingRatio = 1f, stiffness = 520f)

fun College.icon(): ImageVector = when (this) {
    College.CAMEK -> CamekIcon
    College.SSEU -> Icons.Outlined.School   // временно, пока нет логотипа СГЭУ
}

@Stable
class CollegeSwitcherState {
    /** 0 — иконка в шапке, 1 — окно открыто (во время пружины может слегка выходить за 1). */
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
        progress.animateTo(1f, OpenSpec)
    }

    suspend fun hide() {
        open = false
        progress.animateTo(0f, CloseSpec)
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
            val p = state.progress.value
            val anchor = (state.anchor ?: Rect.Zero).translate(-rootOffset)

            val maxW = constraints.maxWidth
            val maxH = constraints.maxHeight
            val margin = SHEET_MARGIN.roundToPx()
            val targetW = min(maxW - 2 * margin, SHEET_MAX_WIDTH.roundToPx()).coerceAtLeast(0)

            val sheet = measurables[0].measure(
                Constraints(
                    minWidth = targetW, maxWidth = targetW,
                    minHeight = 0, maxHeight = (maxH - 2 * margin).coerceAtLeast(0),
                )
            )
            val targetH = sheet.height

            // Прямоугольник окна: от границ иконки до центра экрана.
            val left = lerp(anchor.left, (maxW - targetW) / 2f, p)
            val top = lerp(anchor.top, (maxH - targetH) * 0.46f, p)
            val w = lerp(anchor.width, targetW.toFloat(), p).coerceAtLeast(1f)
            val h = lerp(anchor.height, targetH.toFloat(), p).coerceAtLeast(1f)
            val radius = lerp(ANCHOR_CORNER.toPx(), SHEET_CORNER.toPx(), p.coerceIn(0f, 1f))

            // Иконка: размер и центр интерполируются от шапки к «шапке окна».
            val iconTarget = ICON_TARGET_SIZE.toPx()
            val iconPx = lerp(min(anchor.width, anchor.height), iconTarget, p)
                .roundToInt().coerceAtLeast(1)
            val icon = measurables[1].measure(Constraints.fixed(iconPx, iconPx))
            val iconCx = left + w / 2f
            val iconCy = top + lerp(anchor.height / 2f, ICON_TOP_PAD.toPx() + iconTarget / 2f, p)

            layout(maxW, maxH) {
                sheet.placeWithLayer(left.roundToInt(), top.roundToInt()) {
                    clip = true
                    shape = RevealShape(w, h, radius)
                    shadowElevation = 18.dp.toPx() * p.coerceIn(0f, 1f)
                }
                icon.place(
                    (iconCx - iconPx / 2f).roundToInt(),
                    (iconCy - iconPx / 2f).roundToInt(),
                    zIndex = 1f,
                )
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
                .graphicsLayer { alpha = ((state.progress.value - 0.35f) / 0.4f).coerceIn(0f, 1f) }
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
