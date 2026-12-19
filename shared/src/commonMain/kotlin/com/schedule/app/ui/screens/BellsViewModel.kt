package com.schedule.app.ui.screens

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.schedule.app.data.model.BellsTable
import com.schedule.app.data.prefs.AppPrefs
import com.schedule.app.data.repository.BellsRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

// ─── BellsViewModel ──────────────────────────────────────────────────────────
// Следит за выбранным колледжем: при смене колледжа (и при ручном обновлении в
// настройках) сразу показывает то, что известно без сети, и параллельно идёт на
// сайт за актуальным временем звонков. Незаконченная синхронизация отменяется,
// если колледж успели переключить (collectLatest).

class BellsViewModel : ViewModel() {

    private val _table = MutableStateFlow(BellsRepository.cached(AppPrefs.college.value))
    val table: StateFlow<BellsTable> = _table.asStateFlow()

    private val _syncing = MutableStateFlow(false)
    val syncing: StateFlow<Boolean> = _syncing.asStateFlow()

    init {
        viewModelScope.launch {
            combine(AppPrefs.college, AppPrefs.refreshTick) { college, _ -> college }
                .collectLatest { college ->
                    _table.value = BellsRepository.cached(college)
                    _syncing.value = true
                    try {
                        BellsRepository.sync(college)?.let { _table.value = it }
                    } finally {
                        _syncing.value = false
                    }
                }
        }
    }
}
