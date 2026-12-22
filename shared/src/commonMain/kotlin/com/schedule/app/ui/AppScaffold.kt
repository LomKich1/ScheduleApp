package com.schedule.app.ui

import com.schedule.app.util.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import com.schedule.app.ui.components.ScreenPushLayer
import com.schedule.app.ui.components.rememberScreenPushState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.util.lerp
import org.jetbrains.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.hazeSource
import com.schedule.app.ui.components.glassBlur
import dev.chrisbanes.haze.rememberHazeState
import androidx.compose.ui.graphics.Color
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.schedule.app.data.prefs.AnimPrefs
import com.schedule.app.data.prefs.AppPrefs
import com.schedule.app.data.prefs.TabAnimMode
import com.schedule.app.ui.components.AppHeader
import com.schedule.app.ui.components.CollegeSwitcherOverlay
import com.schedule.app.ui.components.WeekMenuOverlay
import com.schedule.app.ui.components.WeekMenuState
import com.schedule.app.ui.components.CollegeSwitcherState
import com.schedule.app.ui.components.LocalWideLayout
import com.schedule.app.ui.components.WIDE_LAYOUT_MIN_WIDTH
import com.schedule.app.ui.components.WideAppHeader
import com.schedule.app.ui.components.DismissDimScrim
import com.schedule.app.ui.components.rememberSwipableProgress
import com.schedule.app.ui.navigation.FloatingPillNav
import com.schedule.app.ui.navigation.Screen
import com.schedule.app.ui.screens.BellsScreen
import com.schedule.app.ui.screens.DebugSettingsScreen
import com.schedule.app.ui.screens.FilesScreen
import com.schedule.app.ui.screens.ScheduleHostScreen
import com.schedule.app.ui.screens.SettingsScreen
import com.schedule.app.ui.theme.AppTheme
import com.schedule.app.ui.theme.LocalAppColors
import com.schedule.app.ui.theme.ThemePreset
import androidx.compose.runtime.collectAsState
import kotlin.math.pow

// ── Длительности ─────────────────────────────────────────────────────────────

// route-заглушка — единственный startDestination NavHost. Сама ничего не
// рисует: вкладки Files/Bells больше не живут внутри NavHost (см. ниже),
// поэтому он отвечает только за Schedule/Settings поверх неё.
private const val TABS_PLACEHOLDER = "tabs_placeholder"

// ─────────────────────────────────────────────────────────────────────────────
@Composable
fun AppScaffold() {
    // Ширина окна решает раскладку: узкое (телефон) — как раньше, вкладки
    // Files/Bells со свайпом; широкое (ПК) — обе колонки сразу, рядом.
    // LocalWideLayout читают и экраны ниже по дереву (ScheduleHostScreen).
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val wide = maxWidth >= WIDE_LAYOUT_MIN_WIDTH
        CompositionLocalProvider(LocalWideLayout provides wide) {
            AppScaffoldBody(wide)
        }
    }
}

@Composable
private fun AppScaffoldBody(wide: Boolean) {
    val c = LocalAppColors.current
    val navController = rememberNavController()
    val backStack by navController.currentBackStackEntryAsState()
    val deepRoute = backStack?.destination?.route ?: TABS_PLACEHOLDER
    val deepScreenOpen = deepRoute != TABS_PLACEHOLDER

    // ── Активная вкладка — состояние ВНЕ NavHost. ───────────────────────────
    // Именно это убирает лаг: Files/Bells больше не уничтожаются и не
    // пересоздаются при каждом переключении, они всегда в композиции —
    // переключение это просто анимация translationX (см. BoxWithConstraints).
    var activeTab by rememberSaveable { mutableStateOf(Screen.Files.route) }

    // Прогресс живого свайп-дисмисса глубокого экрана (Schedule/Settings):
    // 0 — экран на месте (дим под ним максимальный), 1 — уехал (дим нулевой).
    // Стартуем с 1f = без дима. Сам дим рисуется ниже, МЕЖДУ пиллом и NavHost.
    var deepScreenDismissProgress by remember { mutableStateOf(1f) }

    // ── Триггеры каскадной анимации появления ────────────────────────────────
    var filesEntranceTrigger by rememberSaveable { mutableStateOf(0) }
    var bellsEntranceTrigger by rememberSaveable { mutableStateOf(0) }

    // Переключение вкладки. animateEntrance=false — для свайпа: контент и так
    // уже был виден на экране всё время перетаскивания пальцем, повторный
    // каскадный "влёт" элементов в конце будет лишним и будет читаться как
    // глюк. Каскад нужен только когда вкладка появляется "внезапно" — по
    // тапу на пилл-навигацию/кнопку назад, или после закрытия глубокого
    // экрана (см. LaunchedEffect(deepScreenOpen) ниже — не трогали).
    fun switchTab(route: String, animateEntrance: Boolean) {
        if (route == activeTab) return
        activeTab = route
        if (animateEntrance) {
            if (route == Screen.Files.route) filesEntranceTrigger++ else bellsEntranceTrigger++
        }
    }

    // Тот же каскад раньше проигрывался и когда мы ЗАКРЫВАЕМ глубокий экран
    // (Schedule/Settings) и возвращаемся на вкладку — по итогам обсуждения в
    // чате это оказалось лишним: Files/Bells и так ВСЁ ЭТО ВРЕМЯ оставались
    // смонтированными и полностью settled под NavHost (их просто закрывал
    // непрозрачный слой сверху, а не пересоздавал) — значит и "влетать"
    // им заново неоткуда и незачем, реплей просто дублировал уже видимое
    // состояние резким скачком в момент, когда popBackStack() уже отработал.
    // Оставлено отключаемым через debug-тумблер (AnimPrefs.
    // replayTabsEntranceOnDeepScreenExit, по умолчанию выключен) — на случай
    // если старый эффект зачем-то всё же нужен.
    var wasDeepScreenOpen by rememberSaveable { mutableStateOf(deepScreenOpen) }
    val replayEntranceOnDeepScreenExit by AnimPrefs.replayTabsEntranceOnDeepScreenExit.collectAsState()

    LaunchedEffect(deepScreenOpen) {
        if (replayEntranceOnDeepScreenExit && wasDeepScreenOpen && !deepScreenOpen) {
            if (activeTab == Screen.Files.route) filesEntranceTrigger++ else bellsEntranceTrigger++
        }
        wasDeepScreenOpen = deepScreenOpen
    }

    // deepScreenOpen по-прежнему нужен для BackHandler ниже и для триггера
    // каскада (см. LaunchedEffect ниже) — а вот отдельный showPill/if-гейт
    // на саму FloatingPillNav убран, см. комментарий у неё самой.

    // Системная кнопка «назад»: если открыта вкладка Bells и нет глубокого
    // экрана сверху — возвращаем на Files, а не выходим из приложения.
    BackHandler(enabled = !wide && !deepScreenOpen && activeTab == Screen.Bells.route) {
        switchTab(Screen.Files.route, animateEntrance = true)
    }

    // Прогресс Files↔Bells поднят на уровень всей функции (а не внутрь
    // Box с вкладками) — он нужен ещё и FloatingPillNav ниже, чтобы
    // индикатор в пилюле синхронно ехал за пальцем во время свайпа, а не
    // просто дожидался финального переключения activeTab.
    var widthPx by remember { mutableStateOf(0f) }

    val animMode by AnimPrefs.mode.collectAsState()
    val tweenDurationMs by AnimPrefs.durationMs.collectAsState()
    val springDamping by AnimPrefs.springDamping.collectAsState()
    val springStiffness by AnimPrefs.springStiffness.collectAsState()
    val parallaxPower by AnimPrefs.parallaxPower.collectAsState()

    // ── DEBUG: полноэкранный Haze-блюр (перф-тест, см. AppPrefs.debugFullscreenBlur) ──
    val debugFullscreenBlur by AppPrefs.debugFullscreenBlur.collectAsState()
    val hazeState = rememberHazeState()

    val activeIndex = if (activeTab == Screen.Files.route) 0 else 1

    // Меню выбора колледжа, вырастающее из иконки в шапке (см. CollegeSwitcher.kt).
    val collegeSwitcher = remember { CollegeSwitcherState() }

    // Меню недель: пилюля в шапке экрана файлов и панель, раскрывающаяся из неё (см. WeekMenu.kt).
    val weekMenu = remember { WeekMenuState() }

    // Экран дня (Ученики/Преподаватели) въезжает справа поверх списка файлов
    // (см. ScreenPush.kt): нижний слой уезжает влево и темнеет, экран можно
    // утащить пальцем назад. В NavHost он больше не живёт.
    val hostPush = rememberScreenPushState()
    val scope = rememberCoroutineScope()

    val swipable = rememberSwipableProgress(
        activeIndex = activeIndex,
        onSwitch = { idx -> switchTab(if (idx == 0) Screen.Files.route else Screen.Bells.route, animateEntrance = false) },
        widthPx = widthPx,
        animMode = animMode,
        tweenDurationMs = tweenDurationMs,
        springDamping = springDamping,
        springStiffness = springStiffness,
        // Сброс каскада — на СТАРТЕ направления жеста, не на завершении
        // свайпа (см. подробный комментарий в rememberSwipableProgress).
        // Тут именно инкремент триггера напрямую, а не switchTab(..., true) —
        // activeTab (и сам факт переключения) должен поменяться только по
        // факту завершённого свайпа/тапа, а не по одному лишь намерению.
        onDragTowardPage = { idx ->
            if (idx == 0) filesEntranceTrigger++ else bellsEntranceTrigger++
        },
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(c.bg)
            // Вертикальные инсеты (статус-бар сверху, навбар/жестовая полоса
            // снизу) СНЯТЫ с корня и раздаются точечно: вкладки Files/Bells,
            // пилл-навигатор, Settings и Debug получают их сами (см. ниже), а
            // экраны расписания (ScheduleHostScreen) — нет: их шапка рисуется
            // ПОД статус-баром (см. ScheduleHeaderRow), а списки скроллятся
            // под жестовую полосу снизу (нижний инсет заложен в их нижний
            // отступ). Раньше отступы жили тут, и вся композиция — включая
            // NavHost, который к тому же клипается AnimatedContent — влезала
            // только в область между барами. Остаются только боковые инсеты
            // (вырезы/навбар в ландшафте).
            .windowInsetsPadding(WindowInsets.systemBars.only(WindowInsetsSides.Horizontal)),
    ) {
        // ── Нижний слой + затемнение + въезжающий экран дня ─────────────────
        // Всё, что внутри underlay, уезжает влево и темнеет, когда сверху въезжает
        // экран дня (см. ScreenPush.kt). Меню колледжей и debug-блюр ниже — вне слоя.
        ScreenPushLayer(
            state = hostPush,
            underlay = {
            // ── Единая шапка ("Расписание" ↔ "Звонки" через flip) ───────────────
            // AppHeader всегда остаётся в композиции, а NavHost рисуется поверх него.
            //
            // .haze(hazeState) — ИСТОЧНИК для блюра — висит именно тут, на
            // Column с шапкой+вкладками, а НЕ на корневом Box. Раньше было на
            // корневом Box (оборачивал в т.ч. NavHost) — блюр молчал ВЕЗДЕ,
            // даже на ярких цветных экранах, что не объяснялось низким
            // контрастом. Подозрение: у каждого пункта назначения NavHost свой
            // graphicsLayer для slide/fade-анимаций Navigation-Compose — это
            // отдельный аппаратный слой, через который Haze на Android местами
            // не может нормально прочитать контент. Плюс архитектурно шапке и
            // будущей строке поиска и не нужно видеть, что творится внутри
            // NavHost (Расписание/Настройки/Debug — это отдельные полноэкранные
            // "поверх всего" экраны) — только вкладки Files/Bells. ВАЖНО для
            // теста: проверять эффект надо, вернувшись на вкладку Files/Bells,
            // а не оставаясь на самом Debug-экране (он живёт внутри NavHost,
            // то есть физически перекрывает эту Column, а не входит в неё).
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    // Узкий экран: нижнего инсета тут нет — вкладки тянутся до самого низа,
                    // под панель навигации и жестовую полосу (фона под ними нет, закрывает
                    // список только сама капсула). Запас снизу задан в самих списках
                    // (rememberNavPillBottomPadding). На ПК панели нет — инсеты как прежде.
                    .windowInsetsPadding(
                        WindowInsets.systemBars.only(
                            if (wide) WindowInsetsSides.Vertical else WindowInsetsSides.Top
                        )
                    )
                    .hazeSource(hazeState),
            ) {
                if (wide) {
                    // ── ПК: Files и Bells рядом, свайпа/пилла нет ───────────────
                    WideAppHeader(
                        onSettingsClick = { navController.navigate(Screen.Settings.route) },
                        switcher = collegeSwitcher,
                        weekMenu = weekMenu,
                    )
                    Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                            FilesScreen(
                                onFileClick = { file -> scope.launch { hostPush.show(file) } },
                                entranceTrigger = filesEntranceTrigger,
                            )
                        }
                        Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                            BellsScreen(entranceTrigger = bellsEntranceTrigger)
                        }
                    }
                } else {
                AppHeader(
                    activeRoute = activeTab,
                    onSettingsClick = { navController.navigate(Screen.Settings.route) },
                    switcher = collegeSwitcher,
                    weekMenu = weekMenu,
                )

                // ── Вкладки: Files и Bells всегда в композиции ──────────────────
                // Раньше тут стоял BoxWithConstraints — он был нужен только ради
                // maxWidth. Теперь ширина нужна ДО входа в scope (чтобы передать
                // её в rememberSwipableProgress и повесить dragModifier на сам
                // контейнер), поэтому вместо BoxWithConstraints — обычный Box с
                // onSizeChanged, а ширина живёт в состоянии (объявлено выше).
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .clipToBounds()
                        .onSizeChanged { widthPx = it.width.toFloat() }
                        .then(swipable.dragModifier),
                ) {
                    val progress = swipable.progress

                    // Files — фоновый слой.
                    val filesOffset = -widthPx * progress
                    val filesScale =
                        if (animMode == TabAnimMode.PARALLAX) {
                            lerp(1f, 0.94f, progress)
                        } else {
                            1f
                        }

                    val filesAlpha =
                        if (animMode == TabAnimMode.PARALLAX) {
                            lerp(1f, 0.55f, progress)
                        } else {
                            1f
                        }

                    // Bells — передний слой.
                    val bellsProgress =
                        if (animMode == TabAnimMode.PARALLAX) {
                            1f - (1f - progress).pow(parallaxPower)
                        } else {
                            progress
                        }

                    val bellsOffset = widthPx * (1f - bellsProgress)

                    val bellsScale =
                        if (animMode == TabAnimMode.PARALLAX) {
                            lerp(0.96f, 1f, bellsProgress)
                        } else {
                            1f
                        }

                    val bellsAlpha =
                        if (animMode == TabAnimMode.PARALLAX) {
                            lerp(0.6f, 1f, bellsProgress)
                        } else {
                            1f
                        }

                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                translationX = filesOffset
                                scaleX = filesScale
                                scaleY = filesScale
                                alpha = filesAlpha
                            },
                    ) {
                        FilesScreen(
                            onFileClick = { file -> scope.launch { hostPush.show(file) } },
                            entranceTrigger = filesEntranceTrigger,
                        )
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                translationX = bellsOffset
                                scaleX = bellsScale
                                scaleY = bellsScale
                                alpha = bellsAlpha
                            },
                    ) {
                        BellsScreen(entranceTrigger = bellsEntranceTrigger)
                    }
                }
                } // else (узкое окно)
            }

            // ── Плавающий пилл-навигатор Files/Bells ────────────────────────────
            // Смонтирован ВСЕГДА (без if (showPill)) и физически лежит НИЖЕ
            // NavHost по z-order — тот же принцип, что и с тумблером/шапкой в
            // ScheduleHostScreen (см. историю правок там): раньше видимость
            // была завязана на дискретное состояние навигации (showPill =
            // !deepScreenOpen), которое переключается ТОЛЬКО в момент, когда
            // navController.popBackStack() уже реально отработал — то есть
            // ПОСЛЕ того как анимация закрытия (что живой свайп, что обычный
            // tap по "назад") полностью доиграла. Из-за этого пилл-навигация
            // резко "выскакивала" уже постфактум, хотя сам экран под NavHost
            // к этому моменту давно был виден и проступал плавно. Теперь пилл
            // всегда в дереве, и его естественно закрывает/открывает опаковый
            // фон Schedule/Settings/DebugSettings, ровно синхронно с тем, как
            // они уезжают — что при живом драге, что при обычном tap-transition
            // самого NavHost (у него тот же slideOutHorizontally).
            if (!wide) FloatingPillNav(
                currentRoute = activeTab,
                onNavigate = { route -> switchTab(route, animateEntrance = true) },
                progress = swipable.progress,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 20.dp),
            )

            // ── Глубокие экраны: Schedule, Settings — Telegram-стиль слайда ─────
            // Дим Files/Bells/пилла под живым свайп-дисмиссом Settings/групп.
            // Лежит МЕЖДУ пиллом и NavHost — пилл затемняется вместе с вкладками,
            // а едущее содержимое NavHost всегда рисуется поверх. См. DismissDimScrim.
            // Пока глубокий экран открыт — дим следует за живым свайпом. Когда он
            // закрыт (в т.ч. обычной кнопкой «назад» — тогда экран закрывается
            // через popBackStack(), а не доигрывает свайп до progress = 1), дим
            // принудительно плавно уводится в 0 — иначе в deepScreenDismissProgress
            // оставался последний прогресс (0f у неоткрытого свайпа) и вкладки
            // навсегда оставались затемнёнными.
            val navDurationMs by AnimPrefs.navDurationMs.collectAsState()
            val closeDimProgress = remember { Animatable(0f) }
            LaunchedEffect(deepScreenOpen) {
                if (deepScreenOpen) {
                    closeDimProgress.snapTo(0f)
                } else {
                    deepScreenDismissProgress = 1f
                    closeDimProgress.animateTo(1f, tween(navDurationMs, easing = FastOutSlowInEasing))
                }
            }
            DismissDimScrim(
                progress = if (deepScreenOpen) deepScreenDismissProgress
                else maxOf(deepScreenDismissProgress, closeDimProgress.value),
            )
            NavHost(
                navController = navController,
                startDestination = TABS_PLACEHOLDER,
                modifier = Modifier.fillMaxSize(),
                enterTransition = {
                    slideInHorizontally(
                        initialOffsetX = { it },
                        animationSpec = tween(
                            navDurationMs,
                            easing = FastOutSlowInEasing,
                        ),
                    ) + fadeIn(animationSpec = tween(navDurationMs - 60))
                },
                exitTransition = {
                    slideOutHorizontally(
                        targetOffsetX = { -it / 4 },
                        animationSpec = tween(
                            navDurationMs,
                            easing = FastOutSlowInEasing,
                        ),
                    ) + fadeOut(animationSpec = tween(navDurationMs - 60))
                },
                popEnterTransition = {
                    slideInHorizontally(
                        initialOffsetX = { -it / 4 },
                        animationSpec = tween(
                            navDurationMs,
                            easing = FastOutSlowInEasing,
                        ),
                    ) + fadeIn(animationSpec = tween(navDurationMs - 60))
                },
                popExitTransition = {
                    slideOutHorizontally(
                        targetOffsetX = { it },
                        animationSpec = tween(
                            navDurationMs,
                            easing = FastOutSlowInEasing,
                        ),
                    ) + fadeOut(animationSpec = tween(navDurationMs - 60))
                },
            ) {
                // Ничего не рисует — вкладки рисует BoxWithConstraints выше.
                composable(TABS_PLACEHOLDER) {
                    Box(Modifier.fillMaxSize())
                }

                composable(Screen.Settings.route) {
                    // Инсеты применяет сам SettingsScreen — внутри свайпаемого слоя с фоном темы.
                    Box(Modifier.fillMaxSize()) {
                        SettingsScreen(
                            onBack = { navController.popBackStack() },
                            onNavigateToDebug = { navController.navigate(Screen.DebugSettings.route) },
                            onDismissProgressChanged = { deepScreenDismissProgress = it },
                        )
                    }
                }

                composable(Screen.DebugSettings.route) {
                    Box(Modifier.fillMaxSize()) {
                        DebugSettingsScreen(
                            onBack = { navController.popBackStack() },
                        )
                    }
                }
            }

            },
            screen = { file, close, onDragProgress ->
                ScheduleHostScreen(file = file, onBack = close, onDismissProgressChanged = onDragProgress)
            },
        )

        // ── DEBUG: полноэкранный блюр поверх вкладок Files/Bells ────────────
        // Перф-щуп перед тем, как тащить frosted-glass конкретно в шапку/бар
        // (см. обсуждение блюра шапки Telegram в чате). Источник — только
        // Column с шапкой+вкладками (см. .haze() выше), НЕ NavHost — так что
        // проверять эффект нужно НА вкладке Files/Bells, а не оставаясь на
        // самом Debug-экране (он отдельный экран внутри NavHost и эту
        // Column физически перекрывает собой).
        if (debugFullscreenBlur) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.systemBars.only(WindowInsetsSides.Vertical))
                    .glassBlur(
                        state = hazeState,
                        background = c.bg,
                        tint = Color.Black.copy(alpha = 0.35f),
                    ),
            )
        }

        // ── Меню недель и меню колледжа — ПОСЛЕДНИМИ, поверх всего (и шапки, и пилла) ──
        WeekMenuOverlay(weekMenu)
        CollegeSwitcherOverlay(collegeSwitcher)
    }
}

@Preview
@Composable
private fun AppScaffoldPreview() {
    AppTheme(preset = ThemePreset.DARK) {
        AppScaffold()
    }
}
