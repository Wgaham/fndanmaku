package com.wgaham.fndanmaku.ui.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.wgaham.fndanmaku.data.fnos.FnosRepo
import com.wgaham.fndanmaku.data.fnos.PlayListItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class LibraryUiState(
    val loading: Boolean = true,
    val loadingMore: Boolean = false,
    val error: String? = null,
    val items: List<PlayListItem> = emptyList(),
    val endReached: Boolean = false,
)

class LibraryViewModel(
    private val repo: FnosRepo,
    private val guid: String,
) : ViewModel() {

    private val _state = MutableStateFlow(LibraryUiState())
    val state: StateFlow<LibraryUiState> = _state.asStateFlow()

    private var page = 0

    init {
        reload()
    }

    fun reload() {
        page = 0
        _state.value = LibraryUiState(loading = true)
        viewModelScope.launch {
            runCatching { repo.items(guid, page = 1) }
                .onSuccess { data ->
                    page = 1
                    _state.value = LibraryUiState(
                        loading = false,
                        items = data.list,
                        // 服务端给了 total，直接按它判断有没有下一页
                        endReached = data.list.size >= data.total,
                    )
                }
                .onFailure { e ->
                    _state.value = LibraryUiState(loading = false, error = e.message ?: "加载失败")
                }
        }
    }

    /** 滚到底拉下一页；手写翻页，不用 Paging 3 */
    fun loadMore() {
        val s = _state.value
        if (s.loading || s.loadingMore || s.endReached) return
        _state.update { it.copy(loadingMore = true) }
        viewModelScope.launch {
            runCatching { repo.items(guid, page = page + 1) }
                .onSuccess { data ->
                    val existing = _state.value.items.map { it.guid }.toHashSet()
                    // 去重是兜底：服务端若忽略 page 会一直回同一页
                    val fresh = data.list.filterNot { it.guid in existing }
                    page += 1
                    _state.update {
                        val merged = it.items + fresh
                        it.copy(
                            loadingMore = false,
                            items = merged,
                            endReached = fresh.isEmpty() || merged.size >= data.total,
                        )
                    }
                }
                .onFailure {
                    _state.update { st -> st.copy(loadingMore = false, endReached = true) }
                }
        }
    }

    companion object {
        private const val PAGE_SIZE = 50
    }
}
