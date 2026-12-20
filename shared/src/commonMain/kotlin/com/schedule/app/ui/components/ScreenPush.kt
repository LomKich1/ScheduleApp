package com.schedule.app.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import com.schedule.app.data.model.ScheduleFile
import com.schedule.app.util.BackHandler
import kotlin.math.pow
import kotlinx.coroutines.launch

// ─── Экран, въезжающий справа («push», как в Telegram / iOS) ──────────────────
//
// Экран дня (Ученики/Преподаватели) въезжает поверх списка файлов справа, а при
// закрытии уезжает обратно. Параметры сняты покадровым замером эталонного видео:
//
//  • Открытие ≈ 300 мс, с торможением: две трети пути за первые ~90 мс, потом
//    плавно доползает (кривая подобрана под замеры с точностью 1–2%).
//  • Закрытие быстрее (≈ 220 мс) и с разгоном: экран ускоряется и улетает вправо.
//  • Экран ПОД ним не стоит на месте: он уезжает влево на PushParallax ширины
//    (медленнее, чем въезжает верхний — отсюда глубина), УМЕНЬШАЕТСЯ до
//    PushUnderlayScale, пока на него заезжают, и затемняется чёрной подложкой до
//    PushDimMax. На закрытии всё то же самое наоборот.
//  • Входящий экран скруглён по углам (PushCornerRadius); по мере того как он
//    занимает весь экран, скругление уходит в ноль, на полном экране углы прямые.
//  • Экран можно тянуть пальцем назад: он идёт 1:1 за пальцем, а сдвиг/затемнение
//    нижнего считаются от его реального положения. Сам жест живёт в
//    SwipableTabProgress (оверскролл-дисмисс на экране групп); сюда он приходит
//    как dragProgress (см. ScreenPushState.drag).
//
// Вся анимация — ОДНО число: «насколько экран въехал» (shownFraction, 0..1) =
// прогресс анимации минус палец. Всё остальное (позиция экрана, сдвиг и затемнение
// нижнего слоя) выводится из него внутри graphicsLayer, то есть без рекомпозиций.

// ── Параметры (главное, что крутить) ─────────────────────────────────────────

/** Длительность открытия, мс. */
internal const val PushOpenMs = 300

/** Кривая открытия: подобрана по замерам эталона (быстрый старт, долгое торможение). */
internal val PushOpenEasing: Easing = CubicBezierEasing(0.20f, 0.40f, 0.30f, 1.0f)

/** Длительность закрытия по полному пути, мс (при закрытии из середины пути — пропорционально). */
internal const val PushCloseMs = 220

/** Кривая закрытия: разгон (экран «улетает»). */
internal val PushCloseEasing: Easing = FastOutLinearInEasing

/** На какую долю ширины экрана уезжает нижний слой, когда верхний въехал полностью. */
internal const val PushParallax = 0.30f

/** Максимальная непрозрачность чёрной подложки над нижним слоем (когда верхний въехал полностью). */
internal const val PushDimMax = 0.85f

/** Во сколько раз уменьшается нижний слой (вокруг центра), когда верхний въехал полностью. 1 — не уменьшается. */
internal const val PushUnderlayScale = 0.92f

/** Радиус скругления углов входящего экрана в начале пути. */
internal val PushCornerRadius = 32.dp

@Stable
class ScreenPushState(initialProgress: Float = 0f) {

    /** Прогресс анимации открытия/закрытия: 0 — экрана нет, 1 — экран на месте. */
    val progress = Animatable(initialProgress)

    /** Живое «утаскивание» пальцем: 0 — не тянут, 1 — утащили за правый край (может быть больше 1). */
    var drag by mutableFloatStateOf(0f)

    var file by mutableStateOf<ScheduleFile?>(null)

    /** Экран «хочет» быть открытым (false с момента начала закрытия). */
    var open by mutableStateOf(false)

    /** Экран нужно держать в композиции (открыт или ещё закрывается). */
    var visible by mutableStateOf(false)

    /** Насколько экран сейчас въехал, 0..1: прогресс минус палец. */
    val shownFraction: Float
        get() = (progress.value - drag).coerceIn(0f, 1f)

    suspend fun show(file: ScheduleFile) {
        if (visible && open) return                 // двойной тап по карточке
        this.file = file
        drag = 0f
        visible = true
        open = true
        val left = 1f - progress.value
        progress.animateTo(1f, tween((PushOpenMs * left).toInt().coerceAtLeast(120), easing = PushOpenEasing))
    }

    suspend fun hide() {
        if (!visible) return
        open = false
        val current = shownFraction
        if (current <= 0.01f) {
            // Экран уже утащен за край пальцем (его докатила пружина жеста) — анимировать нечего.
            progress.snapTo(0f)
            drag = 0f
            if (!open) visible = false
            return
        }
        // Закрытие стартует с того места, где экран находится прямо сейчас (с учётом
        // пальца), и дальше едет по обычной кривой.
        progress.snapTo(current)
        drag = 0f
        progress.animateTo(0f, tween((PushCloseMs * current).toInt().coerceAtLeast(100), easing = PushCloseEasing))
        if (!open) visible = false
    }

    companion object {
        /**
         * Сохраняем только «экран открыт»: после пересоздания активности (поворот)
         * он возвращается сразу открытым, без анимации.
         */
        val Saver: Saver<ScreenPushState, List<Any>> = Saver(
            save = { s ->
                val f = s.file
                if (s.visible && s.open && f != null) {
                    listOf(f.name, f.dayLabel, f.dateLabel, f.downloadUrl, f.isToday)
                } else emptyList()
            },
            restore = { l ->
                if (l.isEmpty()) {
                    ScreenPushState()
                } else {
                    ScreenPushState(initialProgress = 1f).also { s ->
                        s.file = ScheduleFile(
                            name = l[0] as String, dayLabel = l[1] as String, dateLabel = l[2] as String,
                            downloadUrl = l[3] as String, isToday = l[4] as Boolean,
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
fun rememberScreenPushState(): ScreenPushState =
    rememberSaveable(saver = ScreenPushState.Saver) { ScreenPushState() }

/**
 * Слой «нижний экран + затемнение + въезжающий экран». [underlay] — всё, что должно
 * уезжать влево и темнеть под входящим экраном (вкладки, шапка, пилл); [screen] — сам
 * входящий экран: получает файл, функцию закрытия с анимацией и колбэк, через который
 * сообщает прогресс живого утаскивания пальцем (0..1.5).
 */
@Composable
fun ScreenPushLayer(
    state: ScreenPushState,
    underlay: @Composable BoxScope.() -> Unit,
    screen: @Composable (file: ScheduleFile, close: () -> Unit, onDragProgress: (Float) -> Unit) -> Unit,
) {
    Box(Modifier.fillMaxSize()) {
        // Нижний слой: уезжает влево медленнее, чем въезжает верхний.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val shown = state.shownFraction
                    val scale = 1f - (1f - PushUnderlayScale) * shown
                    scaleX = scale
                    scaleY = scale
                    translationX = -PushParallax * size.width * shown
                },
            content = underlay,
        )
        if (state.visible) ScreenPushContent(state, screen)
    }
}

@Composable
private fun ScreenPushContent(
    state: ScreenPushState,
    screen: @Composable (file: ScheduleFile, close: () -> Unit, onDragProgress: (Float) -> Unit) -> Unit,
) {
    val file = state.file ?: return
    val scope = rememberCoroutineScope()
    val close: () -> Unit = { scope.launch { state.hide() } }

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

    // Чёрная подложка над нижним слоем. Растёт быстрее, чем путь верхнего экрана
    // (степень < 1): в эталоне к 40% пути затемнение уже около половины. Она же
    // не пускает тапы вниз, пока экран открыт.
    Box(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer { alpha = PushDimMax * state.shownFraction.pow(0.65f) }
            .background(Color.Black)
            .pointerInput(Unit) { detectTapGestures { } },
    )

    // Сам экран.
    Box(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                val shown = state.shownFraction
                translationX = size.width * (1f - shown)
                // Скругление полное, пока экран въехал меньше чем на 3/4, и затем
                // линейно уходит в ноль к полному экрану. На полном экране (и в покое)
                // клип выключен вовсе — он стоит дорого и там не нужен.
                val radius = PushCornerRadius.toPx() * ((1f - shown) * 4f).coerceIn(0f, 1f)
                clip = radius > 0.5f
                if (clip) shape = RoundedCornerShape(radius)
            }
            // Пока экран закрывается, нажатия в нём не принимаем.
            .blockTouches(!state.open),
    ) {
        CompositionLocalProvider(LocalViewModelStoreOwner provides storeOwner) {
            screen(file, close) { state.drag = it }
        }
    }
}
