package com.schedule.app.ui.components

import androidx.compose.runtime.remember
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.schedule.app.ui.navigation.Screen

// ─── Нижняя граница шапки ─────────────────────────────────────────────────────
//
// Шапка сообщает родителю, что она ниже НА [HeaderBottomRaise] короче, чем на
// самом деле: само содержимое (название, иконки) стоит ровно там же, где стояло,
// а список под шапкой начинается на столько же выше — линия, по которой
// прокручиваемые карточки скрываются под шапкой, поднимается. Нижние dp шапки при
// этом просто «вылезают» за её границу и рисуются под списком (в них пусто: кнопки
// шапки заканчиваются на 56dp от верха, а высота шапки — 64dp).
// Чтобы линия поднялась ещё выше или опустилась — меняется одно это число.

/** Высота шапки (стандартный TopAppBar). */
internal val HeaderHeight = 64.dp

/** На сколько шапка «короче» для родителя. Не больше 8dp: ниже начинаются кнопки шапки. */
internal val HeaderBottomRaise = 6.dp

private fun Modifier.raiseBottomEdge(by: Dp): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    val cut = by.roundToPx().coerceIn(0, placeable.height)
    layout(placeable.width, placeable.height - cut) { placeable.place(0, 0) }
}

// ─── Единая шапка приложения (Material 3 TopAppBar) ───────────────────────────
//
//  Одна шапка на уровне AppScaffold для Files/Bells; смена подписи
//  "Расписание" ↔ "Звонки" идёт через FlipTransitionText.
//  Кнопка настроек доступна с обеих вкладок.
//  windowInsets = 0: вертикальные инсеты уже сняты родителем (AppScaffold).

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppHeader(
    activeRoute: String,
    onSettingsClick: () -> Unit,
    switcher: CollegeSwitcherState,
    weekMenu: WeekMenuState,
) {
    val title = if (activeRoute == Screen.Files.route) "Расписание" else "Звонки"

    TopAppBar(
        modifier = Modifier.raiseBottomEdge(HeaderBottomRaise),
        title = {
            // Иконка колледжа — кнопка (см. CollegeSwitcher.kt). Область нажатия
            // 48dp, поэтому блок сдвинут на -12dp (иконка стоит там же, где стояла),
            // а название сдвинуто на столько же назад — отступ между ними прежний (12dp).
            Row(verticalAlignment = Alignment.CenterVertically) {
                CollegeHeaderIcon(switcher, Modifier.offset(x = (-12).dp))
                Box(Modifier.offset(x = (-12).dp)) {
                    FlipTransitionText(
                        text = title,
                        color = MaterialTheme.colorScheme.onSurface,
                        fontSize = MaterialTheme.typography.titleLarge.fontSize,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        },
        actions = {
            // Пилюля выбора недели — только на экране файлов; на «Звонках» (там расписание
            // не по неделям) плавно сворачивается вместе со сменой названия.
            AnimatedVisibility(
                visible = activeRoute == Screen.Files.route,
                enter = fadeIn() + expandHorizontally(),
                exit = fadeOut() + shrinkHorizontally(),
            ) {
                WeekPill(weekMenu, Modifier.padding(end = 4.dp))
            }
            SettingsButton(onSettingsClick) {
                Icon(
                    imageVector = Icons.Outlined.Settings,
                    contentDescription = "Настройки",
                )
            }
        },
        windowInsets = WindowInsets(0),
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.background,
            actionIconContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        ),
    )
}

// ─── Шапка для широкого окна (ПК) ─────────────────────────────────────────────
//
//  Files и Bells показываются рядом, поэтому flip-переход названия не нужен:
//  над левой колонкой — "Расписание" с иконкой, над правой — "Звонки" и
//  кнопка настроек справа. Колонки делят ширину 50/50 — ровно как панели
//  под шапкой в AppScaffold.

@Composable
fun WideAppHeader(
    onSettingsClick: () -> Unit,
    switcher: CollegeSwitcherState,
    weekMenu: WeekMenuState,
) {
    Row(
        modifier = Modifier
            .raiseBottomEdge(HeaderBottomRaise)
            .fillMaxWidth()
            .height(HeaderHeight)
            .background(MaterialTheme.colorScheme.background),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier.weight(1f).padding(start = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CollegeHeaderIcon(switcher, Modifier.offset(x = (-12).dp))
            Text(
                text = "Расписание",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.offset(x = (-12).dp),
            )
            // Выбор недели — над списком файлов, в конце левой колонки.
            Spacer(Modifier.weight(1f))
            WeekPill(weekMenu, Modifier.padding(end = 16.dp))
        }
        Row(
            modifier = Modifier.weight(1f).padding(start = 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Звонки",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            SettingsButton(onSettingsClick) {
                Icon(
                    imageVector = Icons.Outlined.Settings,
                    contentDescription = "Настройки",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

// Кнопка настроек с тем же вжатием, что у карточек; мелкий элемент сжимаем сильнее
@Composable
private fun SettingsButton(onClick: () -> Unit, content: @Composable () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val press = rememberPressProgress(interaction)
    IconButton(
        onClick = onClick,
        modifier = Modifier.pressSquish(press, pressedScale = 0.82f),
        interactionSource = interaction,
        content = content,
    )
}
