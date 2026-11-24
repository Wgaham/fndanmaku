package com.wgaham.fndanmaku.ui.search

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.wgaham.fndanmaku.data.fnos.PlayListItem
import com.wgaham.fndanmaku.di.AppContainer
import com.wgaham.fndanmaku.ui.component.ErrorBox
import com.wgaham.fndanmaku.ui.component.LoadingBox
import com.wgaham.fndanmaku.ui.component.PosterImage
import com.wgaham.fndanmaku.ui.component.ScoreBadge

/**
 * 全局搜索页（2026-11-05）：紧凑搜索条 + 海报墙（列数按最小卡宽 110dp 自适应）。
 *
 * 搜索条是**手搓的 40dp 圆角条**（`BasicTextField` + 底色），不是 `OutlinedTextField`——
 * 后者默认 56dp 高、还自带描边和浮动 label，塞进顶栏会显得又高又笨（2026-11-05 用户反馈"太高"）。
 * 进页面自动聚焦弹键盘；回车（IME Search）与右侧「搜索」按钮等效。
 */
@Composable
fun SearchScreen(
    onBack: () -> Unit,
    onOpenDetail: (PlayListItem) -> Unit,
) {
    val vm: SearchViewModel = viewModel(
        factory = viewModelFactory { initializer { SearchViewModel(AppContainer.repo) } }
    )
    val state by vm.state.collectAsStateWithLifecycle()
    val focus = remember { FocusRequester() }

    LaunchedEffect(Unit) { focus.requestFocus() }

    Scaffold(
        topBar = {
            SearchHeader(
                keyword = state.keyword,
                focusRequester = focus,
                onKeywordChange = vm::onKeywordChange,
                onSearch = vm::search,
                onBack = onBack,
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when {
                state.loading -> LoadingBox()
                state.error != null -> ErrorBox(state.error!!, onRetry = vm::search)
                state.items.isNotEmpty() -> LazyVerticalGrid(
                    // 与媒体库页同一条规则：最小卡宽 104dp 自适应列数
                    // （本机 3 列；360dp 手机也是 3 列，600dp 平板 5 列。2026-11-10 由 110dp 下调）
                    columns = GridCells.Adaptive(minSize = 104.dp),
                    contentPadding = PaddingValues(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(state.items) { item -> ResultCell(item) { onOpenDetail(item) } }
                }
                state.searched -> EmptyHint("没有找到「${state.keyword.trim()}」，换个词试试")
                else -> EmptyHint("输入关键字后按搜索")
            }
        }
    }
}

/** 顶栏：← + 紧凑搜索条 + 搜索 */
@Composable
private fun SearchHeader(
    keyword: String,
    focusRequester: FocusRequester,
    onKeywordChange: (String) -> Unit,
    onSearch: () -> Unit,
    onBack: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(start = 2.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack, modifier = Modifier.size(40.dp)) {
            Text("←", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
        }
        Spacer(Modifier.width(2.dp))
        SearchField(
            keyword = keyword,
            focusRequester = focusRequester,
            onKeywordChange = onKeywordChange,
            onSearch = onSearch,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onSearch, enabled = keyword.isNotBlank()) { Text("搜索") }
    }
}

/** 40dp 圆角搜索条：放大镜 + 输入 + 清空 */
@Composable
private fun SearchField(
    keyword: String,
    focusRequester: FocusRequester,
    onKeywordChange: (String) -> Unit,
    onSearch: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier
            .height(40.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MagnifierIcon(Modifier.size(15.dp), muted)
        Spacer(Modifier.width(8.dp))
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (keyword.isEmpty()) {
                Text("搜剧名 / 番名", style = MaterialTheme.typography.bodyMedium, color = muted.copy(alpha = 0.7f))
            }
            BasicTextField(
                value = keyword,
                onValueChange = onKeywordChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onSearch() }),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focusRequester),
            )
        }
        if (keyword.isNotEmpty()) {
            Box(
                Modifier
                    .size(18.dp)
                    .clip(CircleShape)
                    .background(muted.copy(alpha = 0.25f))
                    .clickable { onKeywordChange("") },
                contentAlignment = Alignment.Center,
            ) {
                Text("×", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurface)
            }
        }
    }
}

/** 手绘放大镜（和首页那颗同一套画法） */
@Composable
private fun MagnifierIcon(modifier: Modifier = Modifier, tint: Color) {
    Canvas(modifier) {
        val stroke = size.minDimension * 0.14f
        drawCircle(
            color = tint,
            radius = size.minDimension * 0.32f,
            center = Offset(size.width * 0.42f, size.height * 0.42f),
            style = Stroke(width = stroke),
        )
        drawLine(
            color = tint,
            start = Offset(size.width * 0.64f, size.height * 0.64f),
            end = Offset(size.width * 0.94f, size.height * 0.94f),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
    }
}

@Composable
private fun EmptyHint(text: String) {
    Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

/** 与媒体库同一套卡片：2:3 海报 + 两行标题 */
@Composable
private fun ResultCell(item: PlayListItem, onClick: () -> Unit) {
    Column(modifier = Modifier.clickable(onClick = onClick)) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
                .clip(RoundedCornerShape(8.dp)),
        ) {
            PosterImage(item.poster, modifier = Modifier.fillMaxSize())
            // 与媒体库/首页同一套评分角标（2026-11-08），无评分时不画
            ScoreBadge(item.vote_average, Modifier.align(Alignment.TopStart).padding(6.dp))
        }
        Text(
            text = item.title.ifBlank { item.parent_title },
            style = MaterialTheme.typography.bodySmall,
            color = Color.White,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}
