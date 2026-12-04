package com.wgaham.fndanmaku.ui.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.wgaham.fndanmaku.data.fnos.FnosRepo
import com.wgaham.fndanmaku.data.fnos.PlayListItem
import com.wgaham.fndanmaku.data.fnos.Season
import com.wgaham.fndanmaku.di.AppContainer
import kotlinx.coroutines.async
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
    /** 整季标记/取消已看的请求进行中（按钮置灰，防连点） */
    val watchedApplying: Boolean = false,
    /**
     * 正在被单集标记请求占用的集 guid（2026-11-29）。
     * 用集合而不是一个布尔：一横排卡片可以同时点几集，只该禁用被点的那几张。
     */
    val episodeApplying: Set<String> = emptySet(),
    /** 一次性的失败提示（UI Toast 后调 [clearWatchedError] 清掉） */
    val watchedError: String? = null,
    /**
     * 首页「继续观看」里属于本剧的最近一条（2026-12-04），续播按钮以它为准。
     *
     * 和 `HomeViewModel.promoteLastPlayed()` 同一套口径：顺序用服务端 `play/list`（按最近播放排），
     * 再用 `AppContainer.lastPlayedGuid/Ts` 把刚播的那条顶到第一位——服务端 record 是异步落库的，
     * 从播放页退回来时常常还查不到，只看服务端会跳回更早的集。
     */
    val lastPlayed: PlayListItem? = null,
) {
    /**
     * 当前季是否**全部已看**（2026-11-29）。
     *
     * 服务端层级不聚合（`season/list` 的 `watched` 恒 0，见 docs/fnos-protocol.md §4 结论 3），
     * 只能按集列表自己算：全部集 `watched == 1` 才算已看；有任意一集没看就是未看。
     * 所以切季 / 刷新集列表后这个值会自动跟着变，不需要额外状态。
     */
    val seasonWatched: Boolean
        get() = episodes.isNotEmpty() && episodes.all { it.watched == 1 }
}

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
            val lastPlayed = lastPlayedOf(seasons, itemGuid)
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
                            lastPlayed = lastPlayed,
                        )
                    }
                    .onFailure { e -> _state.value = DetailUiState(loading = false, error = e.message ?: "加载失败") }
            } else {
                // 默认季，优先级（2026-12-04 调整）：
                //   ① 首页「继续观看」那条所在的季——用户在追哪季就停哪季，和首页一致；
                //   ② 从「继续观看」进来时导航参数带过来的季（seasonHint）；
                //   ③ 第 1 季；
                //   ④ 集数最多的季。
                // 不能直接取 first——「冰果」的季列表第一项是「特别篇」（只有 1 个 OAD），
                // 进来就显示 1 集、播放按钮还写着"播放 第 1 集"，和正片完全对不上（2026-11-03 发现）。
                val defaultIndex = seasons.indexOfFirst { it.guid == lastPlayed?.parent_guid }
                    .takeIf { it >= 0 }
                    ?: seasons.indexOfFirst { seasonHint.isNotBlank() && it.guid == seasonHint }.takeIf { it >= 0 }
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
                    lastPlayed = lastPlayed,
                )
                loadEpisodes(seasons[defaultIndex].guid)
            }
        }
    }

    /**
     * 首页「继续观看」里属于本剧的最近一条（2026-12-04）。
     *
     * 口径与 `HomeViewModel.promoteLastPlayed()` 完全一致：顺序信服务端 `play/list`
     * （它按最近播放排），但用 `AppContainer.lastPlayedGuid/Ts` 把刚播的那条顶到第一位、
     * 进度换成播放器里的真实位置——`play/record` 是异步落库的，从播放页退回来时常常还没写进去，
     * 只看服务端会跳回更早的集（用户实测过这个现象）。
     *
     * 归属判定：有季列表时看 `parent_guid` 命中哪一季；电影（无季）看 guid 是否就是条目自己。
     */
    private suspend fun lastPlayedOf(seasons: List<Season>, itemGuid: String): PlayListItem? {
        val list = runCatching { repo.continueWatching() }.getOrDefault(emptyList())
        if (list.isEmpty()) return null
        val localGuid = AppContainer.lastPlayedGuid
        val ordered = if (localGuid.isBlank()) {
            list
        } else {
            val i = list.indexOfFirst { it.guid == localGuid }
            if (i > 0) listOf(list[i]) + list.filterIndexed { k, _ -> k != i } else list
        }
        val hit = ordered.firstOrNull { item ->
            if (seasons.isEmpty()) item.guid == itemGuid else seasons.any { s -> s.guid == item.parent_guid }
        } ?: return null
        return if (hit.guid == localGuid && AppContainer.lastPlayedTs > 0) {
            hit.copy(ts = AppContainer.lastPlayedTs)
        } else {
            hit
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
     *
     * ⚠️ **什么时候调**：不能只靠 `ON_RESUME`（2026-11-29 用户报"返回后不刷新"）。
     * 退出播放页的两笔写入（`play/record` + 95% 自动标记已看）都在 `PlayerActivity.onStop`
     * 的 IO 协程里异步发出，`ON_RESUME` 常常比它们先到，那一次拉回来的是**退出前**的数据
     * （进度停在 15 秒前、`watched` 仍是 0）。
     * 所以真正的"写完了"信号是 `AppContainer.playbackWrites`（见 [PlayerViewModel.reportOnExit]），
     * `DetailScreen` 订阅它，值一变就再拉一次。`ON_RESUME` 那次保留作为兜底。
     */
    fun refreshEpisodes() {
        val s = _state.value
        if (s.loading) return
        viewModelScope.launch {
            val index = s.seasonIndex
            val target = if (s.seasons.isEmpty()) {
                guid
            } else {
                s.seasons.getOrNull(index)?.guid ?: return@launch
            }
            // 「继续观看」那条也要一起刷：播放页可能刚换了集，服务端 play/list 的顺序变了，
            // 只刷 episodes 会让续播按钮还指着上一集（2026-12-04）
            val lp = async { lastPlayedOf(s.seasons, guid) }
            runCatching { repo.episodes(target) }
                .onSuccess { eps ->
                    // 期间用户可能切了季：季变了就丢掉这次结果，别把 A 季的集塞给 B 季
                    val cur = _state.value
                    if (cur.seasons.isNotEmpty() &&
                        (cur.seasonIndex != index || cur.seasons.getOrNull(cur.seasonIndex)?.guid != target)
                    ) return@onSuccess
                    _state.update { it.copy(episodes = eps, lastPlayed = lp.await()) }
                }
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

    /**
     * 整季标记 / 取消已看（2026-11-29）。
     *
     * 服务端按**季 guid** 级联处理，一次请求就够（实测 24/24 集同时变），不用逐集循环。
     * 副作用：标记会把该季每集的 `ts`（播放进度）清零，取消标记不恢复 —— 所以 UI 必须在
     * 标记前弹确认框（见 `DetailScreen` 的 `pendingWatched`）。
     *
     * 成功后重拉集列表：`watched` / `ts` 都是服务端状态，只改本地会与「播放 第 x 集」
     * 和进度条对不上。
     */
    fun setSeasonWatched(watched: Boolean) {
        val s = _state.value
        if (s.watchedApplying) return
        val seasonGuid = s.seasons.getOrNull(s.seasonIndex)?.guid ?: return
        _state.update { it.copy(watchedApplying = true, watchedError = null) }
        viewModelScope.launch {
            runCatching { repo.setWatched(seasonGuid, watched) }
                .onSuccess {
                    runCatching { repo.episodes(seasonGuid) }
                        .onSuccess { eps ->
                            _state.update {
                                it.copy(episodes = eps, watchedApplying = false)
                            }
                        }
                        .onFailure {
                            // 标记已经成功了，只是没法立刻刷新：留个提示，用户可以退回重进
                            _state.update {
                                it.copy(watchedApplying = false, watchedError = "已标记，但刷新选集失败")
                            }
                        }
                }
                .onFailure { e ->
                    _state.update {
                        it.copy(watchedApplying = false, watchedError = e.message ?: "标记失败")
                    }
                }
        }
    }

    /** Toast 已经显示过，清掉一次性提示 */
    fun clearWatchedError() = _state.update { it.copy(watchedError = null) }

    /**
     * 单集标记 / 取消已看（2026-11-29）。
     *
     * 只对**集** guid 调，绝不能传季/剧的 guid（那会级联清掉整季进度，见 docs/fnos-protocol.md §4）。
     * 与整季一样有破坏性副作用：标记会把该集 `ts` 清零，取消不恢复 —— 但只影响这一集，
     * 所以不弹确认框（整季才弹）。
     *
     * 成功后做**局部更新**而不是重拉集列表：一横排卡片重拉会整行重组、闪一下，
     * 而 `watched` / `ts` 这两个字段的服务端行为已实证（标记 → watched=1, ts=0），
     * 直接照它改本地即可。失败则不动列表，只弹一句提示。
     */
    fun setEpisodeWatched(ep: PlayListItem, watched: Boolean) {
        val s = _state.value
        if (ep.guid in s.episodeApplying) return
        _state.update { it.copy(episodeApplying = it.episodeApplying + ep.guid, watchedError = null) }
        viewModelScope.launch {
            runCatching { repo.setWatched(ep.guid, watched) }
                .onSuccess {
                    _state.update { st ->
                        st.copy(
                            episodes = st.episodes.map {
                                if (it.guid != ep.guid) it
                                else it.copy(watched = if (watched) 1 else 0, ts = if (watched) 0.0 else it.ts)
                            },
                            episodeApplying = st.episodeApplying - ep.guid,
                        )
                    }
                }
                .onFailure { e ->
                    _state.update {
                        it.copy(
                            episodeApplying = it.episodeApplying - ep.guid,
                            watchedError = e.message ?: "标记失败",
                        )
                    }
                }
        }
    }
}