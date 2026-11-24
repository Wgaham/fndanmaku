package com.wgaham.fndanmaku.ui.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.wgaham.fndanmaku.LibraryKey
import com.wgaham.fndanmaku.data.fnos.PlayListItem
import com.wgaham.fndanmaku.di.AppContainer
import com.wgaham.fndanmaku.ui.component.LoadingSpinner
import com.wgaham.fndanmaku.ui.component.ErrorBox
import com.wgaham.fndanmaku.ui.component.LoadingBox
import com.wgaham.fndanmaku.ui.component.PosterImage
import com.wgaham.fndanmaku.ui.component.ScoreBadge

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    key: LibraryKey,
    onBack: () -> Unit,
    onOpenDetail: (PlayListItem) -> Unit,
) {
    val vm: LibraryViewModel = viewModel(
        key = key.guid,
        factory = viewModelFactory {
            initializer { LibraryViewModel(AppContainer.repo, key.guid) }
        },
    )
    val state by vm.state.collectAsStateWithLifecycle()
    val gridState = rememberLazyGridState()

    val shouldLoadMore by remember {
        derivedStateOf {
            val last = gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            last >= gridState.layoutInfo.totalItemsCount - 9
        }
    }
    LaunchedEffect(shouldLoadMore, state.items.size) {
        if (shouldLoadMore && state.items.isNotEmpty()) vm.loadMore()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(key.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Text("←", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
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
                state.items.isEmpty() -> ErrorBox("这个库里没有内容")
                else -> LazyVerticalGrid(
                    state = gridState,
                    // 按最小卡宽自适应（2026-11-08；2026-11-10 下限 110dp → 104dp）：
                    // 360dp 宽的手机（如 iQOO Neo3，系统显示放大后 sw360dp）算下来是
                    // (360−24+10)/(104+10) = 3.01 → **3 列**（卡宽 105dp）；
                    // 110dp 时同一台机器只剩 2 列（卡宽 163dp），封面被拉得过大。
                    // 本机 392dp 仍是 3 列（卡宽 116dp，与改前一致），600dp 平板 4 → 5 列。
                    // 104 是"2:3 封面 + 两行标题"还看得清的下限，首页库卡行/搜索页用同一个数字。
                    columns = GridCells.Adaptive(minSize = 104.dp),
                    contentPadding = PaddingValues(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(state.items) { item ->
                        ItemCell(item) { onOpenDetail(item) }
                    }
                    if (state.loadingMore) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                                LoadingSpinner(size = 18.dp)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ItemCell(item: PlayListItem, onClick: () -> Unit) {
    Column(modifier = Modifier.clickable(onClick = onClick)) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
                .clip(RoundedCornerShape(8.dp)),
        ) {
            PosterImage(item.poster, modifier = Modifier.fillMaxSize())
            // 评分角标（2026-11-08）：与首页精选同一套组件，`vote_average <= 0` 时整个不画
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
