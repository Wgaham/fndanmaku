package com.wgaham.fndanmaku

import android.app.Activity
import android.os.SystemClock
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation3.runtime.NavEntryDecorator
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.LocalNavAnimatedContentScope
import androidx.navigation3.ui.NavDisplay
import com.wgaham.fndanmaku.ui.detail.DetailScreen
import com.wgaham.fndanmaku.ui.home.HomeScreen
import com.wgaham.fndanmaku.ui.library.LibraryScreen
import com.wgaham.fndanmaku.ui.mine.MineScreen
import com.wgaham.fndanmaku.ui.search.SearchScreen
import com.wgaham.fndanmaku.ui.settings.SettingsScreen

/**
 * 登录之后的主导航（B6）：底部只有「首页 / 我的」两个 Tab。
 *
 * 两个 Tab 是同一个返回栈的两个根，Tab 之间直接替换栈底：
 * 这样切回首页时 HomeKey 的 entry 会被销毁重建，首页数据自然会重拉一次
 * （切换服务器后不需要额外的刷新信号）。
 */

/** 连按返回退出的时间窗：第一次提示，窗口内第二次才真的退出 */
private const val EXIT_WINDOW_MS = 2000L

/**
 * 页面转场时长（2026-11-12）。Nav3 默认是 **700ms** 淡入淡出（`DEFAULT_TRANSITION_DURATION_MILLISECOND`），
 * 太长——转场期间整屏点不动（见 [SceneInputGuard]），700ms 会让人觉得"点了没反应"，这里缩到 200ms。
 */
private const val NAV_TRANSITION_MS = 200

/**
 * 转场期间屏蔽触摸（2026-11-12）。
 *
 * Nav3 的坑：`pop` 时 `targetContentZIndex = initialZIndex - 1f`（见 NavDisplay 源码），
 * 也就是**返回时离场的那一屏 zIndex 更高、仍然画在最上层且仍然吃触摸**，直到转场结束才销毁
 * （`snapshotFlow { transition.isRunning }` 里才清 sceneMap）。表现就是：
 * 进入媒体库后立刻返回，之后一小段时间里点屏幕，点到的是"正在淡出的媒体库"那一屏 →
 * 触发它网格里对应卡片的点击，打开详情页。
 *
 * 这里用转场自己的状态判定：`currentState != targetState` 说明还在动画中（两屏都在），
 * 此时所有 entry 都用 `PointerEventPass.Initial` 把事件吃掉，谁都不响应；settle 之后立刻恢复。
 * 顺带也解决了"推入新页的头一瞬点到旧页"和连点开两页的问题。
 *
 * 做成 [NavEntryDecorator] 而不是逐个 entry 包一层：只在这里写一次，新加的页面自动受保护。
 */
@Composable
private fun SceneInputGuard(content: @Composable () -> Unit) {
    val scope = LocalNavAnimatedContentScope.current
    val settled = scope.transition.currentState == scope.transition.targetState
    Box(
        Modifier
            .fillMaxSize()
            .then(if (settled) Modifier else Modifier.swallowPointerInput())
    ) {
        content()
    }
}

/** 在 Initial pass 消费掉所有指针事件：父节点先过一遍，子节点的 clickable 就再也收不到 */
private fun Modifier.swallowPointerInput(): Modifier = pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            event.changes.forEach { it.consume() }
        }
    }
}

@Composable
fun MainNavigation(onLogout: () -> Unit) {
    val backStack = rememberNavBackStack(HomeKey)
    val current = backStack.lastOrNull()
    val atRoot = backStack.size == 1

    val context = LocalContext.current

    fun switchTab(key: NavKey) {
        if (backStack.lastOrNull() == key) return
        backStack.clear()
        backStack.add(key)
    }

    // 首页 / 我的 是平级根页面：返回键不切 Tab，而是"连按两次退出 App"。
    // 第一次给 Toast 提示，2 秒内再按才真正退出。
    var lastBackAt by remember { mutableLongStateOf(0L) }
    val onBackAtRoot: () -> Unit = {
        val now = SystemClock.elapsedRealtime()
        if (now - lastBackAt <= EXIT_WINDOW_MS) {
            (context as? Activity)?.finish()
        } else {
            lastBackAt = now
            Toast.makeText(context, "再次返回退出应用", Toast.LENGTH_SHORT).show()
        }
    }

    // 栈里只有一条时 NavDisplay 不一定接管返回键，这里自己也拦一道，两条路径共用同一份判定
    BackHandler(enabled = atRoot, onBack = onBackAtRoot)

    Scaffold(
        contentWindowInsets = androidx.compose.foundation.layout.WindowInsets(0, 0, 0, 0),
        bottomBar = {
            if (atRoot) {
                BottomTabs(
                    homeSelected = current is HomeKey,
                    mineSelected = current is MineKey,
                    onSelectHome = { switchTab(HomeKey) },
                    onSelectMine = { switchTab(MineKey) },
                )
            }
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        NavDisplay(
            modifier = Modifier.fillMaxSize().padding(padding),
            backStack = backStack,
            // 每个 entry 的内容都过一遍 SceneInputGuard（默认的 saveable 状态装饰器要一起带上，
            // 传了自己的 list 就等于覆盖默认值）
            entryDecorators = listOf(
                rememberSaveableStateHolderNavEntryDecorator(),
                remember {
                    NavEntryDecorator<NavKey> { entry ->
                        SceneInputGuard { entry.Content() }
                    }
                },
            ),
            // 默认 700ms 太长，见 NAV_TRANSITION_MS；预测性返回（侧滑）仍用系统默认 spring
            transitionSpec = {
                fadeIn(tween(NAV_TRANSITION_MS)) togetherWith fadeOut(tween(NAV_TRANSITION_MS))
            },
            popTransitionSpec = {
                fadeIn(tween(NAV_TRANSITION_MS)) togetherWith fadeOut(tween(NAV_TRANSITION_MS))
            },
            onBack = {
                if (backStack.size > 1) backStack.removeLastOrNull() else onBackAtRoot()
            },
            entryProvider = entryProvider {
                entry<HomeKey> {
                    HomeScreen(
                        onOpenLibrary = { backStack.add(LibraryKey(it.guid, it.title)) },
                        onOpenSearch = { backStack.add(SearchKey) },
                        onOpenDetail = { item ->
                            backStack.add(
                                DetailKey(
                                    guid = item.guid,
                                    title = item.title.ifBlank { item.parent_title },
                                    poster = item.poster,
                                    overview = item.overview,
                                    score = item.vote_average,
                                    year = item.air_date.take(4),
                                    backdrop = item.backdrop,
                                )
                            )
                        },
                    )
                }
                entry<SearchKey> {
                    SearchScreen(
                        onBack = { backStack.removeLastOrNull() },
                        onOpenDetail = { item ->
                            backStack.add(
                                DetailKey(
                                    guid = item.guid,
                                    title = item.title.ifBlank { item.parent_title },
                                    poster = item.poster,
                                    overview = item.overview,
                                    score = item.vote_average,
                                    year = item.air_date.take(4),
                                    backdrop = item.backdrop,
                                )
                            )
                        },
                    )
                }
                entry<MineKey> {
                    MineScreen(
                        onOpenSettings = { backStack.add(SettingsKey) },
                        onLogout = onLogout,
                    )
                }
                entry<SettingsKey> {
                    SettingsScreen(onBack = { backStack.removeLastOrNull() })
                }
                entry<LibraryKey> { key ->
                    LibraryScreen(
                        key = key,
                        onBack = { backStack.removeLastOrNull() },
                        onOpenDetail = { item ->
                            backStack.add(
                                DetailKey(
                                    guid = item.guid,
                                    title = item.title.ifBlank { item.parent_title },
                                    poster = item.poster,
                                    overview = item.overview,
                                    score = item.vote_average,
                                    year = item.air_date.take(4),
                                    backdrop = item.backdrop,
                                )
                            )
                        },
                    )
                }
                entry<DetailKey> { key ->
                    DetailScreen(key = key, onBack = { backStack.removeLastOrNull() })
                }
            },
        )
    }
}

@Composable
private fun BottomTabs(
    homeSelected: Boolean,
    mineSelected: Boolean,
    onSelectHome: () -> Unit,
    onSelectMine: () -> Unit,
) {
    // surface 与 background 同色（0xFF101416），用 surfaceContainerLow + 顶部分隔线把导航栏分出来
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.2f))
            Row(
                modifier = Modifier.fillMaxWidth().navigationBarsPadding().height(56.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TabItem("首页", homeSelected, Modifier.weight(1f), onSelectHome)
                TabItem("我的", mineSelected, Modifier.weight(1f), onSelectMine)
            }
        }
    }
}

@Composable
private fun TabItem(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    Column(
        modifier = modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        // 无图标依赖：用一条短横杠表示选中态
        Box(
            Modifier
                .width(18.dp)
                .height(3.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(if (selected) color else Color.Transparent)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontSize = 12.sp,
            color = color,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}
