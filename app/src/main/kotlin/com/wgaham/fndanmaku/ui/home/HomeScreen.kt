package com.wgaham.fndanmaku.ui.home

import androidx.compose.foundation.Canvas
import androidx.compose.material3.IconButton
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.wgaham.fndanmaku.data.fnos.MediaLibrary
import com.wgaham.fndanmaku.data.fnos.PlayListItem
import com.wgaham.fndanmaku.di.AppContainer
import com.wgaham.fndanmaku.ui.component.ErrorBox
import com.wgaham.fndanmaku.ui.component.LoadingBox
import com.wgaham.fndanmaku.ui.component.PosterImage
import com.wgaham.fndanmaku.ui.component.ScoreBadge
import com.wgaham.fndanmaku.ui.component.SectionHeader
import com.wgaham.fndanmaku.ui.player.PlayerActivity

/**
 * 首页（B5 + B6）：自上而下为 媒体库入口 → 继续观看 → 按媒体库分区的横向海报。
 * 设置类入口全部移到「我的」，这里不再放。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    onOpenLibrary: (MediaLibrary) -> Unit,
    onOpenDetail: (PlayListItem) -> Unit,
    onOpenSearch: () -> Unit,
) {
    val context = LocalContext.current
    val vm: HomeViewModel = viewModel(
        factory = viewModelFactory { initializer { HomeViewModel(AppContainer.repo) } }
    )
    val state by vm.state.collectAsStateWithLifecycle()

    // 从播放页回来时进度刚补报过，这里静默换掉「继续观看」那一行（首次进入不算）
    // 用 LifecycleEventEffect 而不是 LifecycleResumeEffect：后者在同一次组合里不会因为
    // "另一个 Activity 盖上来再退出"重新触发（2026-11-01 实测没刷到）。
    var firstResume by remember { mutableStateOf(true) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (firstResume) firstResume = false else vm.refreshContinueWatching()
    }

    // 播放页把进度写完后的信号（2026-11-29，与详情页同一套）。
    // 上面的 ON_RESUME 往往早于退出补报落库（那几笔写入是异步发出的），等它跑完再拉一次，
    // 否则「继续观看」的进度条和排序会停在退出前的状态。StateFlow 带当前值，
    // 写完成时首页还在 stopped 也没关系，回到前台会拿到最新值补刷。
    val writeTick by AppContainer.playbackWrites.collectAsStateWithLifecycle()
    LaunchedEffect(writeTick) {
        if (writeTick > 0) vm.refreshContinueWatching()
    }

    // 继续观看被重排后，横向列表要回到最左端（LazyRow 会按 key 保住滚动位置）
    val continueListState = rememberLazyListState()
    val headGuid = state.continueWatching.firstOrNull()?.guid
    LaunchedEffect(headGuid) {
        if (!headGuid.isNullOrBlank()) continueListState.scrollToItem(0)
    }

    // 库卡拼贴用的封面：按库 guid 预先分好组，避免每个卡在重组时重复扫全表
    val postersByLibrary = remember(state.sections) {
        state.sections.associate { section ->
            section.library.guid to section.items.map { it.poster }.filter { it.isNotBlank() }
        }
    }

    // 库卡宽度按"最小卡宽"自适应。用屏幕宽算而不是 BoxWithConstraints：
    // BoxWithConstraints 走的是 subcompose，每次测量都要多跑一遍组合，纯属浪费。
    val screenWidth = LocalConfiguration.current.screenWidthDp.dp
    // 一屏放几张（2026-11-08）：与库页/搜索页同一条规则 —— 卡片最小 110dp。
    // 本机 392dp → 3 张（114.7dp，与改前完全一致）；更宽的屏自动升到 4~5 张，卡片不会被拉大。
    // 库的数量多于可视张数时 LazyRow 本来就能横滑。
    val perScreen = ((screenWidth - HOME_ROW_PADDING * 2) / (HOME_CARD_MIN_WIDTH + HOME_CARD_SPACING))
        .toInt().coerceAtLeast(1)
    val libraryCardWidth =
        (screenWidth - HOME_ROW_PADDING * 2 - HOME_CARD_SPACING * (perScreen - 1)) / perScreen
    // 库卡是三张 2:3 竖版海报并排，所以容器必须是 3×2 : 3 = 2:1。
    // 2026-11-08 从 16:10 改过来：16:10 的每片（38×72dp，比例 0.53）与 2:3（0.667）对不上，
    // Crop 按高度铺满后每片横向被裁掉约 20%，海报是居中裁的，人脸和标题经常被切掉一半；
    // 改成 2:1 后每片严格 2:3，裁切量为 0，也不必为了补裁掉的画面去要更大的图。
    // 加行内上下各 8dp 的 padding
    val libraryRowHeight = libraryCardWidth / 2f + 16.dp

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text("肥牛Player", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                },
                actions = {
                    // 放大镜用手绘（项目不引图标库）
                    IconButton(onClick = onOpenSearch) {
                        val tint = MaterialTheme.colorScheme.onSurfaceVariant
                        Canvas(Modifier.size(22.dp)) {
                            val stroke = 2.dp.toPx()
                            drawCircle(
                                color = tint,
                                radius = size.minDimension * 0.30f,
                                center = Offset(size.width * 0.42f, size.height * 0.42f),
                                style = Stroke(width = stroke),
                            )
                            drawLine(
                                color = tint,
                                start = Offset(size.width * 0.63f, size.height * 0.63f),
                                end = Offset(size.width * 0.93f, size.height * 0.93f),
                                strokeWidth = stroke,
                                cap = StrokeCap.Round,
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when {
                state.loading -> LoadingBox()
                state.error != null -> ErrorBox(state.error!!, onRetry = vm::reload)
                else -> PullToRefreshBox(
                    isRefreshing = state.refreshing,
                    onRefresh = vm::refresh,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
                    if (state.libraries.isNotEmpty()) {
                        item(key = "libraries_row") {
                            // 参考主界面：一行三张库卡，尺寸按屏宽均分（不再固定 200dp）
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = HOME_ROW_PADDING, vertical = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(HOME_CARD_SPACING),
                                // 固定高度：见文件末尾「嵌套 Lazy 列表」说明
                                modifier = Modifier.height(libraryRowHeight),
                            ) {
                                items(state.libraries, key = { it.guid }) { lib ->
                                    LibraryCard(
                                        lib = lib,
                                        posters = postersByLibrary[lib.guid].orEmpty(),
                                        width = libraryCardWidth,
                                    ) { onOpenLibrary(lib) }
                                }
                            }
                        }
                    }
                    if (state.continueWatching.isNotEmpty()) {
                        item(key = "cw_header") { SectionHeader("继续观看") }
                        item(key = "cw_row") {
                            LazyRow(
                                state = continueListState,
                                contentPadding = PaddingValues(horizontal = 16.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                // 固定高度：见文件末尾「嵌套 Lazy 列表」说明
                                modifier = Modifier.height(CONTINUE_ROW_HEIGHT),
                            ) {
                                items(state.continueWatching, key = { it.guid }) { item ->
                                    // 2026-11-08 用户改定：封面 → 直接起播（用户故事 1 的快捷入口）；
                                    // 标题/季集文字 → 进详情页。原来整卡只能起播，想先看看详情就没路可走。
                                    ContinueCard(
                                        item = item,
                                        onPlay = {
                                            context.startActivity(PlayerActivity.intent(context, item.guid))
                                        },
                                        onOpenDetail = {
                                            // 「继续观看」的条目是**集**，详情页要的是**剧**的 guid，
                                            // 所以换成 parent_guid、标题换成剧名（tv_title）再打开；
                                            // 电影没有 parent_guid，回落自身 guid。
                                            onOpenDetail(
                                                item.copy(
                                                    guid = item.parent_guid.ifBlank { item.guid },
                                                    title = item.tv_title.ifBlank { item.title },
                                                )
                                            )
                                        },
                                    )
                                }
                            }
                        }
                    }
                    // 分区标题与海报行必须是两个独立的 item（合成一个时，LazyRow 在其中拿到的
                    // 高度约束无界，会被迫全量测量行内 12 张卡 → 见文件末尾「嵌套 Lazy 列表」）。
                    //
                    // 但不能写成两个独立的 items() 块——那样所有标题会先排完、再排所有海报行，
                    // 顺序全乱。必须用 forEach + item() 按「标题→行→标题→行」交替追加。
                    state.sections.forEach { section ->
                        item(key = "hdr_${section.library.guid}") {
                            SectionHeader(
                                title = section.library.title,
                                // 分区标题右侧的 › 也一并点进库，比只点标题好按
                                modifier = Modifier.clickable { onOpenLibrary(section.library) },
                                trailing = {
                                    Text("›", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                },
                            )
                        }
                        item(key = "row_${section.library.guid}") {
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 16.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                // 固定高度：见文件末尾「嵌套 Lazy 列表」说明
                                modifier = Modifier.height(POSTER_ROW_HEIGHT),
                            ) {
                                items(section.items, key = { it.guid }) { item ->
                                    PosterCard(item) { onOpenDetail(item) }
                                }
                            }
                        }
                    }
                    }
                }
            }
        }
    }
}

/*
 * ── 嵌套 Lazy 列表的高度约定 ───────────────────────────────────────────
 *
 * 竖向 LazyColumn 的 item 拿到的高度约束是无界的（maxHeight = Infinity）。
 * 把横向 LazyRow 直接放进这种 item 里，LazyRow 为了算出自己多高，
 * 会把行内**所有**子项都测量一遍（而不是只测可见的那几张）。
 * 首页每个分区有 12 张卡，滚动时反复全量测量 → UI 线程 measure/layout 卡顿。
 *
 * 解法：给每个横向 LazyRow 一个确定的 height，让 LazyList 只需要测可见项。
 * 下面的高度必须和卡片内部各段的固定高度对得上，改卡片排版时要同步改这里。
 */

/** 分区海报卡：宽 118dp + 封面 2:3 + 标题 2 行 + 副标题 1 行 */
private val POSTER_ROW_HEIGHT: Dp = 177.dp + 34.dp + 18.dp

/**
 * 库卡行的横向留白与卡间距。
 * 一屏能放几张由 [HOME_CARD_MIN_WIDTH] 反推（见 HomeScreen 里的 perScreen）。
 *
 * ⚠️ 这里**故意**与库页/搜索页的 `GridCells.Adaptive(104.dp)` 不同值（2026-11-10）：
 * 库页那两个网格在 360dp 宽的手机上会被 110dp 算成 2 列（封面被拉到 163dp），所以降到 104dp 得 3 列；
 * 而首页库卡行是**横向滚动**的，露出第 3 张的一部分也能滑过去看，2 张并不难看，降到 104dp 也不会
 * 让 360dp 机器多出一列（都是 2），只会把 600dp 平板的 4 张顶成 5 张 —— 所以保持 110dp 不动。
 */
private val HOME_ROW_PADDING: Dp = 16.dp
private val HOME_CARD_MIN_WIDTH: Dp = 110.dp
private val HOME_CARD_SPACING: Dp = 8.dp

/**
 * 继续观看卡：宽 180dp + 封面 16:9 + 标题 1 行 + 季集信息 1 行。
 *
 * 封面高度由宽度按 16:9 算出来：`play/list` 返回的 poster 实测是**横版剧照**（1920×1081 / 3840×2160），
 * 不是竖版海报。原来写死 102dp（180:102 = 1.765），比 16:9 略窄，会裁掉一点点左右；
 * 现在严格同比，裁切为 0，行高也跟着这个常量走，不会再出现"卡高与封面高对不上"。
 */
private val CONTINUE_CARD_WIDTH: Dp = 180.dp
private val CONTINUE_COVER_HEIGHT: Dp = CONTINUE_CARD_WIDTH * 9f / 16f
private val CONTINUE_ROW_HEIGHT: Dp = CONTINUE_COVER_HEIGHT + 6.dp + 20.dp + 16.dp

/**
 * 继续观看封面请求的服务端宽度。
 * 180dp 在本机（1080×2400 / 440dpi = 2.75x）要 495px，原来共用的 400 档只有需求宽度的 80%，
 * 每张都被放大 1.24 倍，观感偏软。取 500 刚好覆盖（+1%）。
 */
private const val CONTINUE_POSTER_WIDTH = 500

/**
 * 继续观看卡：**封面 → 起播**，**下面的标题/季集文字 → 详情页**（2026-11-08 用户改定）。
 * 两个点击区各自独立，卡片本身不挂 clickable（避免"点哪都起播"）。
 */
@Composable
private fun ContinueCard(item: PlayListItem, onPlay: () -> Unit, onOpenDetail: () -> Unit) {
    Column(modifier = Modifier.width(CONTINUE_CARD_WIDTH).height(CONTINUE_ROW_HEIGHT)) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(CONTINUE_COVER_HEIGHT)
                .clip(RoundedCornerShape(10.dp))
                .clickable(onClick = onPlay),
        ) {
            PosterImage(
                item.poster.ifBlank { "" },
                modifier = Modifier.fillMaxSize(),
                width = CONTINUE_POSTER_WIDTH,
            )
            if (item.duration > 0) {
                LinearProgressIndicator(
                    progress = { (item.ts / item.duration).toFloat().coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .align(Alignment.BottomCenter),
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        // 文字区吃掉剩余高度（title 20 + 季集 16 = 36dp，正好是行高的余量），
        // 用 weight 而不是 wrap，点击区更接近"整块文字"而不是只有字形那么大。
        Column(Modifier.fillMaxWidth().weight(1f).clickable(onClick = onOpenDetail)) {
            Text(
                // 参考主界面：大标题是剧名，下面一行只写季/集
                text = item.tv_title.ifBlank { item.title.ifBlank { item.parent_title } },
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.height(20.dp),
            )
            val position = episodeLabel(item)
            if (position.isNotEmpty()) {
                Text(
                    text = position,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.height(16.dp),
                )
            }
        }
    }
}

/** 「第 1 季 · 第 3 集」；电影等没有集号的只返回季/空串 */
private fun episodeLabel(item: PlayListItem): String = listOfNotNull(
    item.season_number.takeIf { it > 0 }?.let { "第 $it 季" },
    item.episode_number.takeIf { it > 0 }?.let { "第 $it 集" },
).joinToString(" · ")

/** 分库推荐用的竖版海报卡：评分角标 + 标题 + 年份，缺字段就不显示，不伪造 */
@Composable
private fun PosterCard(item: PlayListItem, onClick: () -> Unit) {
    Column(modifier = Modifier.width(118.dp).height(POSTER_ROW_HEIGHT).clickable(onClick = onClick)) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(177.dp)
                .clip(RoundedCornerShape(8.dp)),
        ) {
            PosterImage(item.poster, modifier = Modifier.fillMaxSize())
            ScoreBadge(
                score = item.vote_average,
                modifier = Modifier.align(Alignment.TopStart).padding(6.dp),
            )
        }
        Text(
            text = item.title.ifBlank { item.parent_title },
            style = MaterialTheme.typography.bodySmall,
            color = Color.White,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.height(34.dp).padding(top = 6.dp),
        )
        val sub = itemSubtitle(item)
        if (sub.isNotEmpty()) {
            Text(
                text = sub,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.height(18.dp).padding(top = 2.dp),
            )
        }
    }
}

/**
 * 媒体库卡片（对齐 `docs/ui/主界面.jpg`）：三张封面拼贴 + 底部名称条。
 * 库本身只有一张 cover，这里优先用该库前三条内容的封面，凑不满就退回 cover。
 *
 * 容器比例 2:1 = 三张 2:3 海报并排，所以每片的 Crop 恰好什么都不裁（见 HomeScreen 里的注释）。
 * 卡矮了（114dp 宽 → 57dp 高），名称条相应收紧成 labelMedium + 3dp 内边距，
 * 背景由实心黑条改为底部渐变，避免在这么矮的卡上切出一条硬边。
 */
@Composable
private fun LibraryCard(
    lib: MediaLibrary,
    posters: List<String>,
    width: Dp,
    onClick: () -> Unit,
) {
    Column(modifier = Modifier.width(width).clickable(onClick = onClick)) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(2f)
                .clip(RoundedCornerShape(10.dp)),
        ) {
            val slices = posters.take(3)
            if (slices.isEmpty()) {
                PosterImage(lib.cover(), modifier = Modifier.fillMaxSize())
            } else {
                Row(Modifier.fillMaxSize()) {
                    slices.forEach { poster ->
                        PosterImage(
                            poster = poster,
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                        )
                    }
                }
            }
            Text(
                text = lib.title,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Transparent, Color.Black.copy(alpha = 0.78f)),
                        )
                    )
                    .padding(vertical = 3.dp),
            )
        }
    }
}

/** 只拼已有的元数据：年份取 air_date 前四位，副标题取 parent_title */
private fun itemSubtitle(item: PlayListItem): String {
    val year = item.air_date.take(4).takeIf { it.length == 4 && it.all(Char::isDigit) }
    return listOfNotNull(year, item.parent_title.takeIf { it.isNotBlank() && it != item.title })
        .joinToString(" · ")
}
