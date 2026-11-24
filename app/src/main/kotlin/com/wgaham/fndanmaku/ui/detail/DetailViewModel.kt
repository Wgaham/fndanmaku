package com.wgaham.fndanmaku.ui.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.wgaham.fndanmaku.data.fnos.FnosRepo
import com.wgaham.fndanmaku.data.fnos.PlayListItem
import com.wgaham.fndanmaku.data.fnos.Season
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class DetailUiState(
    val loading: Boolean = true,
    val error: String? = null,
    val seasons: List<Season> = emptyList(),
    val seasonIndex: Int = 0,
    val episodes: List<PlayListItem> = emptyList(),
    val episodesLoading: Boolean = false,
    /** 宽幅大图（`GET /item/{guid}` 的 backdrops），拿不到就是空串，页面回落到剧照 */
    val backdrop: String = "",
    /**
     * 竖版海报（同接口的 `posters`）。
     * 从首页「继续观看」进详情时，导航参数带的是**横版剧照**（play/list 的 poster），
     * 直接拿去填左下那块 2:3 的海报位会被裁得很惨，所以这里用接口的真海报覆盖（2026-11-08）。
     */
    val poster: String = "",
    /** 剧简介：同样用来覆盖导航参数（继续观看带过来的是**单集**简介，不是剧的） */
    val overview: String = "",
    /**
     * 条目（剧/电影）评分，来自 `GET /item/{guid}`（2026-11-08）。
     * 页面优先显示**当前选中季**的评分，季没有评分时才回落这里——从「继续观看」进来时
     * 导航参数带的是单集评分（实测为 0），不覆盖就会整天不显示评分。
     */
    val score: Double = 0.0,
)

class DetailViewModel(
    private val repo: FnosRepo,
    private val guid: String,
) : ViewModel() {

    private val _state = MutableStateFlow(DetailUiState())
    val state: StateFlow<DetailUiState> = _state.asStateFlow()

    init {
        reload()
    }

    fun reload() {
        _state.value = DetailUiState(loading = true)
        viewModelScope.launch {
            // 2026-11-08：guid 不一定是「剧」——从首页「继续观看」进来时，`play/list` 的
            // `parent_guid` 指向的是**季**（实测 `GET /item/{季guid}` 返回 `type=Season`），
            // 而季下面没有 `season/list` → 会退化成"单集"分支、季切换按钮直接不出现。
            // 所以先查一次条目，按 `type` 往上找到剧（最多两层：Episode → Season → TV）。
            // 媒体库/搜索进来时第一次查到的就是 TV/Movie，循环不执行，行为与之前一致。
            var itemGuid = guid
            var detail = repo.itemDetail(itemGuid)
            var seasonHint = ""
            var hops = 0
            while (hops++ < 2 && detail.parent_guid.isNotBlank() &&
                (detail.type == "Season" || detail.type == "Episode")
            ) {
                if (detail.type == "Season") seasonHint = detail.guid
                itemGuid = detail.parent_guid
                detail = repo.itemDetail(itemGuid)
            }
            val seasons = runCatching { repo.seasons(itemGuid) }.getOrDefault(emptyList())
            val backdrop = detail.backdrops
            if (seasons.isEmpty()) {
                // 电影/单集：本身就是可播放项
                runCatching { repo.episodes(itemGuid) }
                    .onSuccess { eps ->
                        _state.value = DetailUiState(
                            loading = false,
                            episodes = eps,
                            backdrop = backdrop,
                            poster = detail.posters,
                            overview = detail.overview,
                            score = detail.vote(),
                        )
                    }
                    .onFailure { e -> _state.value = DetailUiState(loading = false, error = e.message ?: "加载失败") }
            } else {
                // 默认季：优先刚才那一集所在的季（从「继续观看」进来时用户正在看这季），
                // 其次是第 1 季，再次是集数最多的那季。
                // 不能直接取 first——「冰果」的季列表第一项是「特别篇」（只有 1 个 OAD），
                // 进来就显示 1 集、播放按钮还写着"播放 第 1 集"，和正片完全对不上（2026-11-03 发现）。
                val defaultIndex = seasons.indexOfFirst { seasonHint.isNotBlank() && it.guid == seasonHint }
                    .takeIf { it >= 0 }
                    ?: seasons.indexOfFirst { it.season_number == 1 }.takeIf { it >= 0 }
                    ?: seasons.indices.maxByOrNull { seasons[it].episode_number } ?: 0
                _state.value = DetailUiState(
                    loading = false,
                    seasons = seasons,
                    seasonIndex = defaultIndex,
                    episodesLoading = true,
                    backdrop = backdrop,
                    poster = detail.posters,
                    overview = detail.overview,
                    score = detail.vote(),
                )
                loadEpisodes(seasons[defaultIndex].guid)
            }
        }
    }

    fun selectSeason(index: Int) {
        val s = _state.value
        if (index == s.seasonIndex || index !in s.seasons.indices) return
        _state.update { it.copy(seasonIndex = index, episodesLoading = true, episodes = emptyList()) }
        viewModelScope.launch { loadEpisodes(s.seasons[index].guid) }
    }

    /**
     * 静默刷新当前季的集列表（2026-11-02 需求：详情页要展示最新的各集观看进度）。
     *
     * 播放页返回时详情页的 ViewModel 是复用的，不会重建，所以不刷新就一直是进来那次的数据——
     * 刚看完那集的进度条不会动。这里只换 episodes（ts/watched 是服务端状态，必须重拉），
     * 不碰 loading，避免整页闪一下。
     */
    fun refreshEpisodes() {
        val s = _state.value
        if (s.loading) return
        viewModelScope.launch {
            val target = if (s.seasons.isEmpty()) {
                guid
            } else {
                s.seasons.getOrNull(s.seasonIndex)?.guid ?: return@launch
            }
            runCatching { repo.episodes(target) }
                .onSuccess { eps -> _state.update { it.copy(episodes = eps) } }
            // 失败就保持原样：后台静默刷新不该弹错误、也不该把已有列表清空
        }
    }

    private suspend fun loadEpisodes(seasonGuid: String) {
        runCatching { repo.episodes(seasonGuid) }
            .onSuccess { eps -> _state.update { it.copy(episodesLoading = false, episodes = eps) } }
            .onFailure { e ->
                _state.update { it.copy(episodesLoading = false, error = e.message ?: "选集加载失败") }
            }
    }
}
