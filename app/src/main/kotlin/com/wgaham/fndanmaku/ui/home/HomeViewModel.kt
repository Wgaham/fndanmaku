package com.wgaham.fndanmaku.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.wgaham.fndanmaku.data.fnos.FnosRepo
import com.wgaham.fndanmaku.data.fnos.MediaLibrary
import com.wgaham.fndanmaku.data.fnos.PlayListItem
import com.wgaham.fndanmaku.di.AppContainer
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 一个媒体库的首页推荐分区（B5）：直接复用 item/list，不做推荐算法 */
data class LibrarySection(
    val library: MediaLibrary,
    val items: List<PlayListItem>,
)

data class HomeUiState(
    val loading: Boolean = true,
    /** 下拉刷新中（保留旧数据，只转指示器） */
    val refreshing: Boolean = false,
    val error: String? = null,
    val continueWatching: List<PlayListItem> = emptyList(),
    val libraries: List<MediaLibrary> = emptyList(),
    val sections: List<LibrarySection> = emptyList(),
)

class HomeViewModel(private val repo: FnosRepo) : ViewModel() {

    private val _state = MutableStateFlow(HomeUiState())
    val state: StateFlow<HomeUiState> = _state.asStateFlow()

    init {
        reload()
    }

    fun reload() {
        _state.update { it.copy(loading = true, error = null) }
        viewModelScope.launch { fetch() }
    }

    /** 下拉刷新：不清屏，只把数据换掉 */
    fun refresh() {
        if (_state.value.refreshing) return
        _state.update { it.copy(refreshing = true) }
        viewModelScope.launch {
            val startedNs = System.nanoTime()
            fetch()
            // 指示器一收到 refreshing=false 就开始退场动画，局域网下拉刷新往往 100ms 就回来了，
            // 屏幕上等于"闪一下"，观感很差（2026-11-09 用户反馈）。这里保证指示器至少转 1s，
            // 数据其实早就换上了，只是让动画演完——纯视觉下限，不影响真实请求耗时。
            val elapsedMs = (System.nanoTime() - startedNs) / 1_000_000
            val remainMs = REFRESH_MIN_VISIBLE_MS - elapsedMs
            if (remainMs > 0) delay(remainMs)
            _state.update { it.copy(refreshing = false) }
        }
    }

    /**
     * 从播放页返回时只刷「继续观看」：进度刚在 onStop 补报过，
     * 整页重拉会白屏一下，这里静默换掉那一行。
     */
    fun refreshContinueWatching() {
        viewModelScope.launch {
            // 等一拍：让播放器那边的退出补报先落库，否则拉回来的还是旧进度
            delay(250)
            runCatching { repo.continueWatching() }
                .onSuccess { list -> _state.update { it.copy(continueWatching = promoteLastPlayed(list)) } }
        }
    }

    /**
     * 服务端的 play/list 顺序要等 record 落库才更新，返回首页往往查得太早。
     * 这里用「最近播放的那一集」本地兜一层：顶到第一位，并把进度换成播放器里的真实位置。
     */
    private fun promoteLastPlayed(list: List<PlayListItem>): List<PlayListItem> {
        val guid = AppContainer.lastPlayedGuid
        if (guid.isBlank() || list.isEmpty()) return list
        val index = list.indexOfFirst { it.guid == guid }
        if (index < 0) return list
        val played = list[index].let {
            if (AppContainer.lastPlayedTs > 0) it.copy(ts = AppContainer.lastPlayedTs) else it
        }
        if (index == 0) return list.mapIndexed { i, item -> if (i == 0) played else item }
        return buildList {
            add(played)
            list.forEachIndexed { i, item -> if (i != index) add(item) }
        }
    }

    private suspend fun fetch() {
        runCatching {
            coroutineScope {
                val libsDeferred = async { repo.libraries() }
                val recentDeferred = async { repo.continueWatching() }
                val libs = libsDeferred.await()
                // 每个库一个请求，并发拉；单个库失败只让这一区消失，不让整页报错
                val sectionDeferred = libs.map { lib ->
                    async {
                        runCatching { repo.items(lib.guid, page = 1, pageSize = SECTION_SIZE) }
                            .getOrNull()?.list.orEmpty()
                            .takeIf { it.isNotEmpty() }
                            ?.let { LibrarySection(lib, it) }
                    }
                }
                HomeUiState(
                    loading = false,
                    continueWatching = promoteLastPlayed(recentDeferred.await()),
                    libraries = libs,
                    sections = sectionDeferred.awaitAll().filterNotNull(),
                )
            }
        }.onSuccess { fresh ->
            _state.update { fresh.copy(refreshing = it.refreshing) }
        }.onFailure { e ->
            _state.update { it.copy(loading = false, error = e.message ?: "加载失败") }
        }
    }

    companion object {
        /** 分区横向滑动的篇幅，够滑两屏即可，不翻页 */
        private const val SECTION_SIZE = 12

        /** 下拉刷新指示器的最短可见时长（ms）：太快收掉像"闪一下"（2026-11-09 用户要求 ≥1s） */
        private const val REFRESH_MIN_VISIBLE_MS = 1_000L
    }
}
