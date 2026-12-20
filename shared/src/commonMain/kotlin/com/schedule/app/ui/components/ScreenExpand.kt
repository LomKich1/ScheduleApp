package com.schedule.app.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import com.schedule.app.data.model.ScheduleFile
import com.schedule.app.util.BackHandler
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

// ─── Экран, раскрывающийся из карточки на весь экран ─────────────────────────
//
// Родственник анимации меню выбора колледжа (см. CollegeSwitcher.kt), только
// растёт не маленькое окно в центре, а ВЕСЬ экран — из карточки дня в списке
// файлов. Закрытие — та же анимация в обратную сторону: экран сжимается обратно
// в карточку. Открытие у экрана своё, помягче, чем у меню: кривая «extra slow in» из
// меню на весь экран выглядела резко (две трети движения за первые 150 мс), поэтому
// здесь дольше и со спокойным стартом, а углы «круглее» (см. ScreenOpenMs ниже).
// Жеста «смахнуть вправо» для выхода больше нет: закрывают стрелкой
// «назад» в шапке или системной кнопкой/жестом «назад».
//
// Как устроено (повторяет меню колледжей):
//  • Вся анимация — ОДИН прогресс [ScreenExpandState.progress] (0 — карточка в
//    списке, 1 — экран на весь экран), tween без перелёта. Открытие — своя кривая
//    и длительность (ScreenOpenMs/ScreenOpenEasing), закрытие — те же, что у меню
//    колледжей (ContainerCloseMs/… в CollegeSwitcher.kt).
//  • Границы карточки берутся в координатах окна при тапе ([ExpandOrigin]).
//    Видимая часть — скруглённый прямоугольник, который растёт от границ карточки
//    до всего экрана; левый верхний угол идёт по дуге (X опережает, Y отстаёт).
//  • Содержимое экрана ВСЕГДА измеряется сразу в полный размер и не
//    перемеряется по ходу анимации — меняются только трансформации слоя, поэтому
//    за кадр нет ни рекомпозиций, ни переразметки внутренностей.
//  • Три слоя в одной «обрезке»: заливка цвета карточки → «лицо» карточки
//    (иконка, день, дата; гаснет в начале) → сам экран (проявляется после).
//    На закрытии всё то же самое наоборот, поэтому карточка «собирается» обратно.
//  • Скругление углов стартует с настоящих углов карточки (они разные у первой,
//    средних и последней карточки группы) и к концу уходит в 0.

// ── Параметры открытия экрана (главное, что крутить, если анимация не нравится) ──

/** Сколько длится раскрытие (мс). У меню колледжей — 720, но оно маленькое. */
internal const val ScreenOpenMs = 1000

/**
 * Кривая раскрытия: спокойный старт и долгий мягкий хвост. К 200 мс набирается
 * ~17% пути, к 400 мс ~64%, к 600 мс ~88% — вместо прежних 81% за 200 мс.
 */
internal val ScreenOpenEasing: Easing = CubicBezierEasing(0.35f, 0f, 0.2f, 1f)

/** Насколько «набухают» углы в середине пути (с реальных углов карточки до этого значения). */
private val ScreenExpandPeakCorner = 32.dp

/** Откуда растёт экран: границы карточки в окне + её место в сгруппированном списке. */
@Immutable
data class ExpandOrigin(
    val bounds: Rect,
    val index: Int,
    val count: Int,
)

@Stable
class ScreenExpandState(initialProgress: Float = 0f) {

    /** 0 — карточка в списке, 1 — экран раскрыт. Всегда в [0, 1]. */
    val progress = Animatable(initialProgress)

    var file by mutableStateOf<ScheduleFile?>(null)
    var origin by mutableStateOf<ExpandOrigin?>(null)

    /** Экран «хочет» быть открытым (false с момента начала закрытия). */
    var open by mutableStateOf(false)

    /** Оверлей нужно держать в композиции (открыт или ещё закрывается). */
    var visible by mutableStateOf(false)

    suspend fun show(file: ScheduleFile, origin: ExpandOrigin) {
        if (visible && open) return            // двойной тап по карточке
        this.file = file
        this.origin = origin
        visible = true
        open = true
        val left = 1f - progress.value
        progress.animateTo(1f, tween((ScreenOpenMs * left).toInt().coerceAtLeast(160), easing = ScreenOpenEasing))
    }

    suspend fun hide() {
        if (!visible) return
        open = false
        progress.animateTo(0f, tween((ContainerCloseMs * progress.value).toInt().coerceAtLeast(160), easing = ContainerCloseEasing))
        if (!open) visible = false
    }

    companion object {
        /**
         * Сохраняем только «экран раскрыт»: после пересоздания активности (поворот)
         * он возвращается сразу открытым, без анимации. Сам прогресс не сохраняем.
         */
        val Saver: Saver<ScreenExpandState, List<Any>> = Saver(
            save = { s ->
                val f = s.file
                val o = s.origin
                if (s.visible && s.open && f != null && o != null) {
                    listOf(
                        f.name, f.dayLabel, f.dateLabel, f.downloadUrl, f.isToday,
                        o.bounds.left, o.bounds.top, o.bounds.right, o.bounds.bottom, o.index, o.count,
                    )
                } else emptyList()
            },
            restore = { l ->
                if (l.isEmpty()) {
                    ScreenExpandState()
                } else {
                    ScreenExpandState(initialProgress = 1f).also { s ->
                        s.file = ScheduleFile(
                            name = l[0] as String, dayLabel = l[1] as String, dateLabel = l[2] as String,
                            downloadUrl = l[3] as String, isToday = l[4] as Boolean,
                        )
                        s.origin = ExpandOrigin(
                            bounds = Rect(l[5] as Float, l[6] as Float, l[7] as Float, l[8] as Float),
                            index = l[9] as Int,
                            count = l[10] as Int,
                        )
                        s.open = true
                        s.visible = true
                    }
                }
            },
        )
    }
}

@Composable
fun rememberScreenExpandState(): ScreenExpandState =
    rememberSaveable(saver = ScreenExpandState.Saver) { ScreenExpandState() }

/**
 * Кладётся поверх всего, что должно быть закрыто раскрытым экраном (но ниже
 * меню колледжей). [content] получает файл и функцию закрытия с анимацией.
 */
@Composable
fun ScreenExpandOverlay(
    state: ScreenExpandState,
    content: @Composable (file: ScheduleFile, close: () -> Unit) -> Unit,
) {
    if (state.visible) ScreenExpandContent(state, content)
}

@Composable
private fun ScreenExpandContent(
    state: ScreenExpandState,
    content: @Composable (file: ScheduleFile, close: () -> Unit) -> Unit,
) {
    val file = state.file ?: return
    val origin = state.origin ?: return
    val scope = rememberCoroutineScope()
    var rootOffset by remember { mutableStateOf(Offset.Zero) }
    val close: () -> Unit = { scope.launch { state.hide() } }
    val faceColor = fileCardContainerColor(file)

    // Объявлен РАНЬШЕ содержимого: обработчики «назад» внутри экрана (закрыть поиск,
    // закрыть пары) регистрируются позже и потому важнее — до этого обработчика
    // дело доходит, только когда внутри экрана закрывать больше нечего.
    BackHandler(enabled = state.open) { close() }

    // Раньше экран жил в NavHost, и его ViewModel'и умирали вместе с записью
    // back stack. Без NavHost их владельцем стала бы Activity, и при открытии
    // другого дня остались бы данные прошлого — поэтому у каждого открытия
    // свой «чистый» владелец, который очищается при закрытии.
    val storeOwner = remember(file.name) {
        object : ViewModelStoreOwner {
            override val viewModelStore = ViewModelStore()
        }
    }
    DisposableEffect(storeOwner) { onDispose { storeOwner.viewModelStore.clear() } }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onGloballyPositioned { rootOffset = it.positionInWindow() },
    ) {
        // Скрим: темнеет вместе с раскрытием; тапы под раскрывающимся экраном не проходят.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = state.progress.value.coerceIn(0f, 1f) }
                .background(Color.Black.copy(alpha = 0.42f))
                .pointerInput(Unit) { detectTapGestures { } },
        )

        Layout(
            modifier = Modifier.fillMaxSize(),
            content = {
                // child 0 — заливка цвета карточки (под всем остальным)
                Box(Modifier.fillMaxSize().background(faceColor))
                // child 1 — «лицо» карточки, гаснет в начале раскрытия
                FileCardFace(file)
                // child 2 — сам экран
                Box(Modifier.fillMaxSize().blockTouches(!state.open)) {
                    CompositionLocalProvider(LocalViewModelStoreOwner provides storeOwner) {
                        content(file, close)
                    }
                }
            },
        ) { measurables, constraints ->
            val p = state.progress.value.coerceIn(0f, 1f)
            val anchor = origin.bounds.translate(-rootOffset)

            val maxW = constraints.maxWidth
            val maxH = constraints.maxHeight
            val full = Constraints.fixed(maxW, maxH)

            // Всё измеряется ОДИН раз в целевом размере; дальше только слой.
            val fill = measurables[0].measure(full)
            val face = measurables[1].measure(
                Constraints.fixed(
                    anchor.width.roundToInt().coerceIn(1, maxW),
                    anchor.height.roundToInt().coerceIn(1, maxH),
                )
            )
            val screen = measurables[2].measure(full)

            // Дуга: X опережает прогресс (ease-out), Y отстаёт (ease-in) — как у меню колледжей.
            val px = lerp(p, 1f - (1f - p) * (1f - p), ContainerArc)
            val py = lerp(p, p * p, ContainerArc)

            val left = lerp(anchor.left, 0f, px)
            val top = lerp(anchor.top, 0f, py)
            val w = lerp(anchor.width, maxW.toFloat(), p).coerceAtLeast(1f)
            val h = lerp(anchor.height, maxH.toFloat(), p).coerceAtLeast(1f)

            // Углы: с настоящих углов карточки (у крайних карточек группы они крупнее) быстро
            // «набухают» до ScreenExpandPeakCorner — пока слой растёт, он остаётся круглым,
            // а не становится острым прямоугольником, — и только к самому концу уходят в 0,
            // чтобы на полном экране были прямые углы.
            val outer = GroupedOuterCorner.toPx()
            val inner = GroupedInnerCorner.toPx()
            val startTop = if (origin.index == 0) outer else inner
            val startBottom = if (origin.index == origin.count - 1) outer else inner
            val peak = ScreenExpandPeakCorner.toPx()
            val bulge = smoothStep(p / 0.35f)                 // 0 → 1: скругление нарастает
            val flatten = 1f - smoothStep((p - 0.7f) / 0.3f)  // 1 → 0: к финалу углы исчезают
            val radiusTop = lerp(startTop, peak, bulge) * flatten
            val radiusBottom = lerp(startBottom, peak, bulge) * flatten

            // Лёгкая тень в середине пути, чтобы растущий слой отделялся от списка;
            // в начале и в конце — ноль (нет «ореола» вокруг карточки и вокруг экрана).
            val shadow = 14.dp.toPx() * (4f * p * (1f - p))

            val faceAlpha = (1f - p / 0.28f).coerceIn(0f, 1f)
            val screenAlpha = ((p - 0.22f) / 0.45f).coerceIn(0f, 1f)

            layout(maxW, maxH) {
                fill.placeWithLayer(0, 0) {
                    translationX = left
                    translationY = top
                    clip = true
                    shape = ScreenExpandShape(w, h, radiusTop, radiusBottom)
                    shadowElevation = shadow
                }
                face.placeWithLayer(0, 0, zIndex = 1f) {
                    translationX = left
                    translationY = top
                    clip = true
                    shape = ScreenExpandShape(w, h, radiusTop, radiusBottom)
                    alpha = faceAlpha
                }
                screen.placeWithLayer(0, 0, zIndex = 2f) {
                    translationX = left
                    translationY = top
                    clip = true
                    shape = ScreenExpandShape(w, h, radiusTop, radiusBottom)
                    alpha = screenAlpha
                }
            }
        }
    }
}

/** Сглаженная ступенька 0 → 1 (без рывков на концах); вне [0, 1] — зажимается. */
private fun smoothStep(x: Float): Float {
    val t = x.coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

/** Скруглённый прямоугольник заданного размера в левом верхнем углу слоя; верхние и нижние углы — разные. */
private class ScreenExpandShape(
    private val width: Float,
    private val height: Float,
    private val radiusTop: Float,
    private val radiusBottom: Float,
) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        Outline.Rounded(
            RoundRect(
                left = 0f, top = 0f, right = width, bottom = height,
                topLeftCornerRadius = CornerRadius(radiusTop),
                topRightCornerRadius = CornerRadius(radiusTop),
                bottomRightCornerRadius = CornerRadius(radiusBottom),
                bottomLeftCornerRadius = CornerRadius(radiusBottom),
            )
        )
}
