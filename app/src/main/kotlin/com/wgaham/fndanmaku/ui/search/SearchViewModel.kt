package com.wgaham.fndanmaku.ui.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.wgaham.fndanmaku.data.fnos.FnosRepo
import com.wgaham.fndanmaku.data.fnos.PlayListItem
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * 全局搜索（2026-11-05）。
 *
 * 走 `GET /search/list?q=`，服务端本身模糊匹配，所以**不做本地二次过滤**，也不做输入防抖——
 * 只在用户按搜索键/点按钮时发一次请求（避免每敲一个字打一发）。
 */
class SearchViewModel(private val repo: FnosRepo) : ViewModel() {

    data class State(
        val keyword: String = "",
        /** 已经发起过至少一次搜索（用来区分"还没搜"和"搜了但没有"） */
        val searched: Boolean = false,
        val loading: Boolean = false,
        val items: List<PlayListItem> = emptyList(),
        val error: String? = null,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private var job: Job? = null

    fun onKeywordChange(v: String) {
        // 改了关键字就把上一次的结果/错误清掉，避免"结果对不上输入框"
        _state.update { it.copy(keyword = v, error = null, searched = false) }
    }

    fun search() {
        val kw = _state.value.keyword.trim()
        if (kw.isEmpty()) return
        job?.cancel()
        _state.update { it.copy(loading = true, error = null) }
        job = viewModelScope.launch {
            val r = runCatching { repo.search(kw) }
            _state.update {
                r.fold(
                    { list -> it.copy(loading = false, searched = true, items = list) },
                    { e -> it.copy(loading = false, searched = true, items = emptyList(), error = e.message ?: "搜索失败") },
                )
            }
        }
    }
}
