package com.schedule.app.ui.screens

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.schedule.app.data.model.College
import com.schedule.app.data.model.ScheduleFile
import com.schedule.app.data.prefs.AppPrefs
import com.schedule.app.data.prefs.WeekSelection
import com.schedule.app.data.repository.ScheduleRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

// ─── UI-состояния FilesScreen ─────────────────────────────────────────────────

sealed interface FilesUiState {
    data object Loading : FilesUiState
    data class Success(val files: List<ScheduleFile>, val source: String) : FilesUiState
    data class Error(val message: String) : FilesUiState
}

// ─── FilesViewModel ───────────────────────────────────────────────────────────
// Источник URL — AppPrefs.yandexUrl. Подписка на combine(yandexUrl, refreshTick,
// college, выбранная неделя) делает ViewModel реактивным: список сам перезагрузится
// при возврате с SettingsScreen (сменился URL), по кнопке «Обновить файлы» (тот же URL),
// при смене колледжа и при выборе недели в меню недель.
// Первая эмиссия (холодный старт) использует кеш, если он есть. Смена ИСТОЧНИКА
// (url / «Обновить» / колледж) — forceRefresh, чтобы не показать устаревшие данные;
// а выбор другой недели — нет: это тот же источник, просто другой срез (у СаМеК — фильтр
// по уже скачанному списку файлов, у БРСО/ПГУТИ дни считаются по календарю), в сеть
// ходить незачем.

class FilesViewModel : ViewModel() {

    private data class Source(val url: String, val tick: Any?, val college: College)

    private val _uiState = MutableStateFlow<FilesUiState>(FilesUiState.Loading)
    val uiState: StateFlow<FilesUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            var previous: Source? = null
            combine(
                AppPrefs.yandexUrl, AppPrefs.refreshTick, AppPrefs.college, WeekSelection.offset,
            ) { url, tick, college, week -> Source(url, tick, college) to week }
                .collectLatest { (source, week) ->
                    val sourceChanged = previous != null && previous != source
                    previous = source
                    loadFiles(source.url, source.college, forceRefresh = sourceChanged, week = week)
                }
        }
    }

    fun refresh() {
        viewModelScope.launch {
            loadFiles(
                AppPrefs.yandexUrl.value, AppPrefs.college.value,
                forceRefresh = true, week = WeekSelection.offset.value,
            )
        }
    }

    private suspend fun loadFiles(url: String, college: College, forceRefresh: Boolean, week: Int?) {
        // Индикатор загрузки — только когда реально ждём (сеть) или показывать пока нечего.
        // Смена недели у БРСО/ПГУТИ мгновенна, и мигать списком на каждый выбор не нужно.
        if (forceRefresh || _uiState.value !is FilesUiState.Success) _uiState.value = FilesUiState.Loading
        runCatching {
            ScheduleRepository.getFiles(url, forceRefresh, college, week)
        }.onSuccess { files ->
            _uiState.value = FilesUiState.Success(
                files  = files,
                source = ScheduleRepository.lastSource,
            )
        }.onFailure { err ->
            _uiState.value = FilesUiState.Error(
                message = err.message ?: "Неизвестная ошибка"
            )
        }
    }
}
