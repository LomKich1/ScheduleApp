package com.schedule.app.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Прогресс нажатия в духе M3 Expressive: 0 — покой, 1 — вжато.
 * Даже при очень быстром тапе элемент сначала доходит до вжатого состояния
 * и только потом пружинит обратно.
 */
@Composable
fun rememberPressProgress(source: InteractionSource): State<Float> {
    val progress = remember(source) { Animatable(0f) }
    LaunchedEffect(source) {
        var job: Job? = null
        source.interactions.collect { interaction ->
            when (interaction) {
                is PressInteraction.Press -> {
                    job?.cancel()
                    job = launch { progress.animateTo(1f, spring(dampingRatio = 0.9f, stiffness = 1400f)) }
                }
                is PressInteraction.Release, is PressInteraction.Cancel -> {
                    val pressing = job
                    job = launch {
                        pressing?.join()
                        progress.animateTo(0f, spring(dampingRatio = 0.55f, stiffness = 700f))
                    }
                }
            }
        }
    }
    return progress.asState()
}

/** Уменьшает элемент по мере нажатия. Значение читается только на этапе отрисовки. */
fun Modifier.pressSquish(progress: State<Float>, pressedScale: Float = 0.96f): Modifier =
    graphicsLayer {
        val scale = 1f - (1f - pressedScale) * progress.value
        scaleX = scale
        scaleY = scale
    }
