package com.wgaham.fndanmaku.ui.detail

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.wgaham.fndanmaku.DetailKey
import com.wgaham.fndanmaku.data.fnos.PlayListItem
import com.wgaham.fndanmaku.di.AppContainer
import com.wgaham.fndanmaku.ui.component.ErrorBox
import com.wgaham.fndanmaku.ui.component.LoadingBox
import com.wgaham.fndanmaku.ui.component.PosterImage
import com.wgaham.fndanmaku.ui.component.SectionHeader
import com.wgaham.fndanmaku.ui.player.PlayerActivity
import com.wgaham.fndanmaku.ui.player.fmt

@Composable
fun DetailScreen(key: DetailKey, onBack: () -> Unit) {
    val vm: DetailViewModel = viewModel(
        key = key.guid,
        factory = viewModelFactory {
            initializer { DetailViewModel(AppContainer.repo, key.guid) }
        },
    )
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current

    // 从播放页返回时静默重拉当前季的集列表（2026-11-02 需求）。
    // 详情页的 ViewModel 是随这条导航项存活的，返回时不重建，不刷新就一直显示进来那次的数据——
    // 刚看完那集的 ts/watched 都不会动。首次进入不刷（reload() 已经拉过一遍了）。
    // 沿用 HomeScreen 的写法：LifecycleResumeEffect 在"另一个 Activity 盖上来再退出"时不会重触发。
    var firstResume by remember { mutableStateOf(true) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (firstResume) firstResume = false else vm.refreshEpisodes()
    }

    // 播放页把进度 / 已看状态**写完**之后的信号（2026-11-29）。
    // 光靠上面的 ON_RESUME 不够：那两笔写入是异步发出的，生命周期回调往往先到，
    // 拉回来的是退出前的旧数据 → 看起来"返回后不刷新"。这里等信号到了再拉一次。
    // StateFlow 有当前值，所以哪怕写完成时详情页还在 stopped（收起状态），回到前台也会补一次。
    val writeTick by AppContainer.playbackWrites.collectAsStateWithLifecycle()
    LaunchedEffect(writeTick) {
        if (writeTick > 0) vm.refreshEpisodes()
    }

    // 简介弹窗：null = 关着；非 null 就是弹窗正文（剧集简介和单集简介共用这一个弹窗）
    var dialog by remember { mutableStateOf<Pair<String, String>?>(null) }

    // 「标记整季已看」确认框（2026-11-29）：该操作会清空本季全部集的播放进度且不可恢复，
    // 见 docs/fnos-protocol.md §4 结论 2，必须先问一次。取消标记不弹（只是把 watched 置 0）。
    var pendingWatched by remember { mutableStateOf(false) }

    // 标记失败的一次性提示
    val watchedError = state.watchedError
    LaunchedEffect(watchedError) {
        if (watchedError != null) {
            Toast.makeText(context, watchedError, Toast.LENGTH_SHORT).show()
            vm.clearWatchedError()
        }
    }

    // 续播目标（2026-12-04）：优先用首页「继续观看」里属于本剧的那条，和首页列表口径一致
    // （服务端 play/list 顺序 + 本地刚播修正，见 DetailViewModel.lastPlayedOf）。
    // 只有它不属于当前选中季时（用户手动切了季）才回退到"本季有进度的集 → 第一集"。
    val resumeEp = remember(state.episodes, state.lastPlayed, state.seasonIndex, state.seasons) {
        val lp = state.lastPlayed
        val curSeason = state.seasons.getOrNull(state.seasonIndex)
        if (lp != null && (curSeason == null || lp.parent_guid == curSeason.guid)) {
            // 集列表里的同一条进度更新（两次请求有先后），能找到就用它
            state.episodes.firstOrNull { it.guid == lp.guid } ?: lp
        } else {
            state.episodes.filter { it.ts > 0.0 }.maxByOrNull { it.episode_number }
                ?: state.episodes.firstOrNull()
        }
    }
    // 大图优先级：条目详情接口的 backdrops（`GET /item/{guid}`，3840×2160 宽幅主视觉）
    //   → 导航参数里带的 backdrop（列表接口不会给，留着以防以后会）
    //   → 第一集剧照（Episode.poster / still_path，1440×810）
    //   → 条目竖版海报（680×1000，裁切后当背景）
    val backdrop = state.backdrop.takeIf { it.isNotBlank() }
        ?: key.backdrop.takeIf { it.isNotBlank() }
        ?: state.episodes.firstOrNull()?.poster?.takeIf { it.isNotBlank() }
        ?: resumeEp?.poster?.takeIf { it.isNotBlank() }
        ?: key.poster
    // 竖版海报与简介：**接口优先**（2026-11-08）。导航参数是列表页顺手带过来的，从「继续观看」
    // 进来时 poster 是横版剧照、overview 是单集简介，直接显示会串味；从媒体库/搜索进来时三者本来就一致，
    // 覆盖等于没副作用。接口失败时仍回落到导航参数。
    val poster = state.poster.takeIf { it.isNotBlank() } ?: key.poster
    val overview = state.overview.takeIf { it.isNotBlank() } ?: key.overview
    // 评分：**当前选中季的评分优先**（季列表自带，切季就跟着变，2026-11-08 用户要求）
    //   → 条目（剧/电影）评分 → 导航参数（从媒体库/搜索进来时就是剧的评分，够用）
    // 从「继续观看」进来时导航参数是**单集**评分（实测 0），前两级就是为了不显示成空白。
    val score = state.seasons.getOrNull(state.seasonIndex)?.vote()?.takeIf { it > 0 }
        ?: state.score.takeIf { it > 0 }
        ?: key.score
    val seasonTitle = state.seasons.getOrNull(state.seasonIndex)?.title.orEmpty()
    val playGuid = resumeEp?.guid ?: key.guid

    // 不用 Scaffold：大图要顶到 y=0 一直盖住状态栏（edge-to-edge 已在 MainActivity 打开），
    // 返回按钮改成浮在大图上的一个圆钮，这样顶部没有一块实心 AppBar 把图切断。
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        if (state.loading) {
            LoadingBox(Modifier.statusBarsPadding())
        } else if (state.error != null && state.episodes.isEmpty()) {
            ErrorBox(state.error!!, onRetry = vm::reload, modifier = Modifier.statusBarsPadding())
        } else {
            LazyColumn(
                contentPadding = PaddingValues(bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxSize().navigationBarsPadding(),
            ) {
                item {
                    Hero(
                        backdrop = backdrop,
                        poster = poster,
                        title = key.title,
                        seasonTitle = seasonTitle,
                        score = score,
                        year = key.year,
                    )
                }

                // 播放入口（参考图正中那颗大胶囊）。右侧的下载/投屏两颗圆按钮按需求不做，
                // 只在右侧放一颗「整季已看」眼睛（2026-11-29）。
                item {
                    PlayBar(
                        label = when {
                            resumeEp == null -> "开始播放"
                            // 电影/单集：列表项不是 Episode，别给它编"第 1 集"
                            resumeEp.type != "Episode" -> if (resumeEp.ts > 0) "继续观看" else "播放"
                            resumeEp.ts > 0 -> "继续观看  第 ${resumeEp.episode_number} 集"
                            else -> "播放  第 ${resumeEp.episode_number} 集"
                        },
                        onPlay = { context.startActivity(PlayerActivity.intent(context, playGuid)) },
                        // 只有真正的「季」才给整季标记；电影没有季这一层，也就不做"整部已看"
                        watched = state.seasonWatched.takeIf { state.seasons.isNotEmpty() },
                        watchedBusy = state.watchedApplying,
                        onToggleWatched = {
                            if (state.seasonWatched) {
                                vm.setSeasonWatched(false)
                            } else {
                                pendingWatched = true
                            }
                        },
                    )
                }

                // 简介：三行 + 「更多」，点开弹窗看全文。长简介不再把选集挤到屏幕外。
                if (overview.isNotBlank()) {
                    item {
                        OverviewBlock(overview) { dialog = "剧情简介" to overview }
                    }
                }

                if (state.seasons.size > 1) {
                    item {
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            itemsIndexed(state.seasons) { index, season ->
                                FilterChip(
                                    selected = index == state.seasonIndex,
                                    onClick = { vm.selectSeason(index) },
                                    label = {
                                        Text(season.title.ifBlank { "第 ${season.season_number} 季" })
                                    },
                                )
                            }
                        }
                    }
                }

                if (state.episodes.isNotEmpty()) {
                    item {
                        SectionHeader("选集") {
                            Text(
                                "共 ${state.episodes.size}",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White.copy(alpha = 0.6f),
                            )
                        }
                    }
                }

                if (state.episodesLoading) {
                    item {
                        Box(
                            Modifier.fillMaxWidth().height(80.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("加载中…", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }

                if (state.episodes.isNotEmpty()) {
                    item {
                        EpisodeCardRow(
                            episodes = state.episodes,
                            applying = state.episodeApplying,
                            // 单集标记不弹确认框：只清这一集自己的进度（整季才弹，那会一次清整季）
                            onToggleWatched = { vm.setEpisodeWatched(it, it.watched != 1) },
                            onPlay = { context.startActivity(PlayerActivity.intent(context, it)) },
                            onMore = { ep ->
                                dialog = ep.title.ifBlank { "第 ${ep.episode_number} 集" } to ep.overview
                            },
                        )
                    }
                }
            }
        }

        // 返回按钮：浮在大图上，跟着状态栏下移。
        // 2026-11-08 用户要求去掉黑色圆形底（在封面上糊一块色块不好看）——改为只给箭头加文字阴影，
        // 亮色剧照上依然看得清，又不破坏大图。
        IconButton(
            onClick = onBack,
            modifier = Modifier
                .statusBarsPadding()
                .padding(start = 8.dp, top = 4.dp)
                .size(38.dp),
        ) {
            Text(
                "←",
                style = MaterialTheme.typography.titleLarge.copy(
                    shadow = Shadow(color = Color.Black.copy(alpha = 0.7f), blurRadius = 12f),
                ),
                color = Color.White,
            )
        }
    }

    dialog?.let { (title, text) ->
        OverviewDialog(title = title, text = text) { dialog = null }
    }

    // 「标记整季已看」确认框：服务端会级联整季并清空每集进度（不可恢复），所以必须问一次
    if (pendingWatched) {
        AlertDialog(
            onDismissRequest = { pendingWatched = false },
            title = { Text("标记整季为已看？", style = MaterialTheme.typography.titleMedium) },
            text = {
                Text(
                    "会把本季全部 ${state.episodes.size} 集标记为已看，" +
                        "并清空它们的播放进度，取消标记也不会恢复。",
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingWatched = false
                    vm.setSeasonWatched(true)
                }) { Text("标记") }
            },
            dismissButton = {
                TextButton(onClick = { pendingWatched = false }) { Text("取消") }
            },
        )
    }
}

/**
 * 顶部大图 + 左侧竖版海报 + 右侧标题/季/评分/年份。
 *
 * 大图 = `GET /item/{guid}` 的 `backdrops`（3840×2160 宽幅主视觉），**不虚化**，只压暗：
 * 整层 0.25 黑幕把亮度降一档，再叠 4 段竖向渐变（顶部深 → 中部透气 → 底部渐入页面背景色）。
 * 参考图里那张图本身是清晰的，观感靠"暗 + 下部接背景"，糊一层反而像没加载出来（2026-11-03 用户确认）。
 */
@Composable
private fun Hero(
    backdrop: String,
    poster: String,
    title: String,
    seasonTitle: String,
    score: Double,
    year: String,
) {
    Box(Modifier.fillMaxWidth().height(HERO_HEIGHT).clipToBounds()) {
        if (backdrop.isNotBlank()) {
            PosterImage(backdrop, Modifier.fillMaxSize(), width = 1080)
            // 整层压暗：参考图的大图明显比原图暗一档，白字才压得住
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.25f)))
        }
        Box(
            Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0f to Color.Black.copy(alpha = 0.45f),
                        0.35f to Color.Black.copy(alpha = 0.18f),
                        0.75f to Color.Black.copy(alpha = 0.35f),
                        1f to MaterialTheme.colorScheme.background,
                    )
                )
        )
        Row(
            Modifier.align(Alignment.BottomStart).padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PosterImage(
                poster,
                Modifier
                    .width(112.dp)
                    .aspectRatio(2f / 3f)
                    .clip(RoundedCornerShape(8.dp)),
            )
            Column(Modifier.weight(1f).padding(start = 14.dp)) {
                Text(
                    title,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (seasonTitle.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        seasonTitle,
                        style = MaterialTheme.typography.titleSmall,
                        color = Color.White.copy(alpha = 0.8f),
                    )
                }
                if (score > 0) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "%.1f 分".format(score),
                        style = MaterialTheme.typography.titleSmall,
                        color = SCORE_COLOR,
                    )
                }
                if (year.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        year,
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White.copy(alpha = 0.65f),
                    )
                }
            }
        }
    }
}

/**
 * 播放入口：胶囊按钮 + 右侧一颗「整季已看」眼睛（参考图里另两颗下载/投屏按钮不做）。
 *
 * 宽度上限 [PLAY_BAR_MAX_WIDTH]（2026-11-08）：手机竖屏可用宽 392−32=360dp，上限刚好等于可用宽，
 * 观感与"整宽胶囊"完全一致；平板横屏（可用 928dp）不再拉成一条横贯屏幕的长条，按参考图靠左放。
 * 2026-11-29 起胶囊右侧固定留给眼睛按钮（[WATCHED_BTN_SIZE] + 8dp 间距），胶囊本身按剩余宽度自适应。
 *
 * @param watched null = 不显示眼睛（电影/单集没有"季"这一层）
 */
@Composable
private fun PlayBar(
    label: String,
    onPlay: () -> Unit,
    watched: Boolean?,
    watchedBusy: Boolean,
    onToggleWatched: () -> Unit,
) {
    Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
        Row(
            modifier = Modifier.widthIn(max = PLAY_BAR_MAX_WIDTH).fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = onPlay,
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier
                    .weight(1f)
                    .height(WATCHED_BTN_SIZE),
            ) {
                Text("▶  $label", style = MaterialTheme.typography.titleMedium, maxLines = 1)
            }
            if (watched != null) {
                WatchedButton(
                    watched = watched,
                    busy = watchedBusy,
                    onClick = onToggleWatched,
                )
            }
        }
    }
}

/** 播放胶囊与眼睛按钮共用高度，保证两条边齐平 */
private val WATCHED_BTN_SIZE = 46.dp

/**
 * 整季已看开关（2026-11-29）：未看 = 空心圆钮 + 灰勾，已看 = 主色实心圆 + 反色勾。
 *
 * 图标统一成对勾（`Icons.Filled.Check`），与选集卡片封面上的单集角标同一套语汇——
 * 原来这里用的是 `Visibility` 眼睛，两处一起看像两种功能（2026-11-29 用户要求对齐）。
 */
@Composable
private fun WatchedButton(watched: Boolean, busy: Boolean, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val bg = if (watched) cs.primary else Color.Transparent
    val fg = if (watched) cs.onPrimary else cs.onSurface
    val borderColor = if (watched) cs.primary else cs.onSurface.copy(alpha = 0.28f)
    Box(
        modifier = Modifier
            .size(WATCHED_BTN_SIZE)
            .clip(CircleShape)
            .background(bg)
            .border(1.dp, borderColor, CircleShape)
            .clickable(enabled = !busy, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Filled.Check,
            contentDescription = if (watched) "取消本季已看" else "标记本季已看",
            tint = if (busy) fg.copy(alpha = 0.4f) else fg,
            modifier = Modifier.size(22.dp),
        )
    }
}

/** 播放胶囊的最大宽度：就是手机竖屏的可用宽度，见 [PlayBar] */
private val PLAY_BAR_MAX_WIDTH = 360.dp

/**
 * 剧情简介：三行，「更多」接在第三行末尾（参考图就是这个排法，不是单独一行右对齐）。
 */
@Composable
private fun OverviewBlock(text: String, onMore: () -> Unit) {
    val style = MaterialTheme.typography.bodySmall.copy(
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        lineHeight = 19.sp,
    )
    InlineMoreText(
        text = text,
        maxLines = 3,
        style = style,
        onMore = onMore,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
    )
}

/**
 * 「正好几行 + 末尾接一个可点的『更多』」。
 *
 * 做法：先用 `TextMeasurer` 判断整段是否超行；超了就二分找出「前 n 个字 + … + 更多」仍能放下 n，
 * 再把「更多」用主色拼进同一个 AnnotatedString。这样「更多」永远跟在省略号后面，
 * 不会像贴右下角那种做法那样和正文分家（参考图 `docs/ui/详情页面.jpg`）。
 *
 * 代价：点击区域是整段文字（Compose 里只给一个 span 挂点击要 `LinkAnnotation`，这里没必要）。
 * 只在溢出时才会可点。
 */
@Composable
private fun InlineMoreText(
    text: String,
    maxLines: Int,
    style: TextStyle,
    onMore: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val measurer = rememberTextMeasurer()
    val moreColor = MaterialTheme.colorScheme.primary
    val moreText = "更多"

    BoxWithConstraints(modifier) {
        val maxWidth = constraints.maxWidth
        val fitted = remember(text, maxWidth, maxLines, style, moreColor) {
            fitWithMore(text, measurer, style, maxWidth, maxLines, moreColor, moreText)
        }
        Text(
            fitted.first,
            style = style,
            modifier = if (fitted.second) Modifier.clickable(onClick = onMore) else Modifier,
        )
    }
}

/** 返回「拼好的文本 to 是否溢出了（即有没有更多）」 */
private fun fitWithMore(
    text: String,
    measurer: TextMeasurer,
    style: TextStyle,
    maxWidth: Int,
    maxLines: Int,
    moreColor: Color,
    moreText: String,
): Pair<AnnotatedString, Boolean> {
    if (maxWidth <= 0 || maxWidth == Constraints.Infinity) return AnnotatedString(text) to false

    fun overflowOf(candidate: String): Boolean = measurer.measure(
        AnnotatedString(candidate),
        style = style,
        maxLines = maxLines,
        constraints = Constraints(maxWidth = maxWidth),
    ).hasVisualOverflow

    if (!overflowOf(text)) return AnnotatedString(text) to false

    fun candidate(n: Int) = text.take(n).trimEnd() + "…" + moreText
    var lo = 0
    var hi = text.length
    while (lo < hi) {
        val mid = (lo + hi + 1) / 2
        if (overflowOf(candidate(mid))) hi = mid - 1 else lo = mid
    }
    val built = buildAnnotatedString {
        append(text.take(lo).trimEnd())
        append("…")
        withStyle(SpanStyle(color = moreColor)) { append(moreText) }
    }
    return built to true
}

/**
 * 简介弹窗：点「关闭」或点弹窗外（Material3 AlertDialog 默认 dismissOnClickOutside=true）都能收。
 * 正文可滚，超长简介不会顶出屏幕。
 */
@Composable
private fun OverviewDialog(title: String, text: String, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, style = MaterialTheme.typography.titleMedium) },
        text = {
            Text(
                text,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.verticalScroll(rememberScrollState()),
            )
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        },
    )
}

/**
 * 图文模式的横向卡片行。
 * ⚠️ 横向 LazyRow 必须给固定高度（AGENTS.md「列表性能约定」），改卡片内部排版要同步改 EPISODE_ROW_HEIGHT。
 *
 * @param applying 正在请求中的集 guid（只有被点的那几张卡会禁用角标）
 */
@Composable
private fun EpisodeCardRow(
    episodes: List<PlayListItem>,
    applying: Set<String>,
    onToggleWatched: (PlayListItem) -> Unit,
    onPlay: (String) -> Unit,
    onMore: (PlayListItem) -> Unit,
) {
    LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxWidth().height(EPISODE_ROW_HEIGHT),
    ) {
        itemsIndexed(episodes) { index, ep ->
            EpisodeCard(
                number = ep.episode_number.takeIf { it > 0 } ?: (index + 1),
                ep = ep,
                applying = ep.guid in applying,
                onToggleWatched = { onToggleWatched(ep) },
                onPlay = { onPlay(ep.guid) },
                onMore = { onMore(ep) },
            )
        }
    }
}

/**
 * 单集卡片。已看态由 [PlayListItem.watched] 决定（0/1 整数，服务端字段）。
 *
 * 已看的两处视觉（2026-11-29 定，2026-12-01 调整）：
 * ① 封面**右上角** 22dp 圆角标，两态与整季按钮对齐：未看 = 空心圆 + 半透明勾，
 *    已看 = 主色实心圆 + 反色勾（**必须常驻**，否则用户不知道这里能点）；
 * ② 封面压一层 45% 黑罩 + 集名转灰：一横排扫过去，看完的卡是暗的，比只靠一个小勾好认
 *    （Netflix / 爱奇艺同一套做法）。已看同时不画进度条——服务端标记会清空 `ts`，本来就没有进度。
 *
 * 角标热区 36dp（视觉 22dp），压在封面**上层**并自己 clickable，所以不会顺带触发"点封面起播"。
 */
@Composable
private fun EpisodeCard(
    number: Int,
    ep: PlayListItem,
    applying: Boolean,
    onToggleWatched: () -> Unit,
    onPlay: () -> Unit,
    onMore: () -> Unit,
) {
    val watched = ep.watched == 1
    // 2026-11-08 用户改定：**只有封面图能点起播**。原来整张 Column 挂 clickable，
    // 点集名/简介/时长都会跳播放页，误触太多（尤其简介文字少、没「更多」时）。
    // 现在 Column 不挂任何点击，点击语义全部交给封面那一层。
    Column(Modifier.width(EPISODE_CARD_WIDTH)) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(EPISODE_THUMB_HEIGHT)
                .clip(RoundedCornerShape(8.dp))
                .clickable(onClick = onPlay),
        ) {
            PosterImage(ep.poster, Modifier.fillMaxSize())
            if (watched) {
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)))
            }
            // 清晰度角标（实测 media_stream.resolutions = ["1080p"]）
            ep.media_stream.resolutions.firstOrNull()?.takeIf { it.isNotBlank() }?.let { res ->
                Text(
                    res,
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 4.dp, bottom = 6.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(Color.Black.copy(alpha = 0.6f))
                        .padding(horizontal = 4.dp, vertical = 1.dp),
                )
            }
            // 观看进度条：与首页「继续观看」同一套（3dp 主色条贴在封面底边）
            if (ep.duration > 0 && ep.ts > 0 && !watched) {
                LinearProgressIndicator(
                    progress = { (ep.ts / ep.duration).toFloat().coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .align(Alignment.BottomCenter),
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            EpisodeWatchedBadge(
                watched = watched,
                busy = applying,
                onClick = onToggleWatched,
                modifier = Modifier.align(Alignment.TopEnd),
            )
        }
        Text(
            "$number. ${ep.title.ifBlank { "第 $number 集" }}",
            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
            // 已看的集名转灰，与封面的暗化配套
            color = if (watched) MaterialTheme.colorScheme.onSurfaceVariant else Color.White,
            // 固定占两行高度：集名只有一行时也把第二行留空，下面的简介才能横向对齐（2026-11-03 用户要求）
            minLines = 2,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp),
        )
        if (ep.overview.isNotBlank()) {
            // 用「更多」而不是参考图的「详情」（2026-11-03 用户指定），位置与主简介一致：接在末行末尾。
            // 简介不在点击区里（只有封面能点），所以这里不用再套"吞点击"那层。
            InlineMoreText(
                text = ep.overview,
                maxLines = 3,
                style = MaterialTheme.typography.labelSmall.copy(
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
                onMore = onMore,
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            )
        }
        if (ep.duration > 0) {
            Text(
                fmt(ep.duration),
                style = MaterialTheme.typography.labelSmall,
                color = Color.White.copy(alpha = 0.6f),
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

/**
 * 集卡片封面右上角的已看角标（2026-11-29，2026-12-01 移到右上 + 未看态改空心勾）。
 *
 * 两态与播放按钮右侧的**整季**按钮严格对齐（同一套"圆 + 对勾"语汇）：
 * - 未看：空心圆（白色细描边）+ 半透明勾
 * - 已看：主色实心圆 + 反色勾
 * 两者底色不同是因为背景不同：整季按钮在页面底色上，角标压在剧照上，所以这里用半透明黑底
 * + 白色描边/白勾保证对比度。
 *
 * 位置在**右上角**：右下被清晰度角标（`1080p`）占着，底边是进度条，上方才是干净区域。
 * 触控热区 [EPISODE_BADGE_TOUCH] 比视觉 22dp 大一圈（Android 建议 44dp，这里受 88dp 封面高度
 * 限制取 36），保证在小卡上也不难按；热区自己 clickable，压在封面上层，不会连带起播。
 */
@Composable
private fun EpisodeWatchedBadge(
    watched: Boolean,
    busy: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    Box(
        modifier = modifier
            .size(EPISODE_BADGE_TOUCH)
            .clickable(
                enabled = !busy,
                onClickLabel = if (watched) "取消本集已看" else "标记本集已看",
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(EPISODE_BADGE_SIZE)
                .clip(CircleShape)
                .background(
                    if (watched) cs.primary.copy(alpha = if (busy) 0.5f else 1f)
                    else Color.Black.copy(alpha = 0.35f)
                )
                .border(
                    width = 1.5.dp,
                    color = if (watched) Color.Transparent else Color.White.copy(alpha = 0.55f),
                    shape = CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Filled.Check,
                contentDescription = null,
                // 未看的勾要半透明：不抢眼但仍看得出"点它=标记已看"，与整季按钮的灰勾同义
                tint = if (watched) cs.onPrimary else Color.White.copy(alpha = if (busy) 0.3f else 0.7f),
                modifier = Modifier.size(13.dp),
            )
        }
    }
}

/** 顶部大图区高度（含状态栏区域——图要顶到屏幕最上沿） */
private val HERO_HEIGHT = 240.dp

/** 评分用的金黄色（对齐参考图，主色蓝留着给按钮） */
private val SCORE_COLOR = Color(0xFFFFC845)

/**
 * 图文卡片：宽度、封面（16:9）、整行高度。
 * 行高 = 封面 88 + 6 + 集名 2 行(~34) + 4 + 简介 3 行(~42) + 2 + 时长(~14) ≈ 190，留点余量给字体放大。
 * ⚠️ 改卡片内部排版（行数/字号）必须同步改这里，LazyRow 是固定高度的。
 */
private val EPISODE_CARD_WIDTH = 156.dp
private val EPISODE_THUMB_HEIGHT = 88.dp

/** 集卡片已看角标：视觉直径 / 触控热区（见 [EpisodeWatchedBadge]）。改这两个值不用动行高。 */
private val EPISODE_BADGE_SIZE = 22.dp
private val EPISODE_BADGE_TOUCH = 36.dp
private val EPISODE_ROW_HEIGHT = 205.dp
