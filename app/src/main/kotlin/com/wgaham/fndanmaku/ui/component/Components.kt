package com.wgaham.fndanmaku.ui.component

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.wgaham.fndanmaku.di.AppContainer

/**
 * 海报/背板统一走 Coil + 带 Authx 的 OkHttpClient（见 App.kt 的 SingletonImageLoader）。
 */
@Composable
fun PosterImage(
    poster: String,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    width: Int = 400,
) {
    val url = remember(poster, width) { AppContainer.repo.imageUrl(poster, width) }
    Box(modifier.background(MaterialTheme.colorScheme.surfaceVariant)) {
        AsyncImage(
            model = url,
            contentDescription = null,
            contentScale = contentScale,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

/**
 * 全项目统一的加载指示器（2026-11-03 换掉 M3 的 `CircularProgressIndicator`）。
 *
 * 为什么自己画：M3 那个在按钮里被约束成矮扁的椭圆（`height(20.dp)` 而没有宽度，比例被压坏），
 * 观感像个歪掉的圈。这里固定成正方形画布，画两层：
 * 一层 18% 透明度的淡轨道 + 一层 300° 的旋转弧，弧用 `sweepGradient` 让尾端自然渐隐，
 * 圆头线帽。任何尺寸都不会变形。
 *
 * ⚠️ 各处加载态都改用这个，不要再散着用 `CircularProgressIndicator`，否则又会大小/观感不一。
 */
@Composable
fun LoadingSpinner(
    modifier: Modifier = Modifier,
    size: Dp = 20.dp,
    color: Color = MaterialTheme.colorScheme.primary,
    strokeWidth: Dp = 2.dp,
) {
    val transition = rememberInfiniteTransition(label = "spinner")
    val angle by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(durationMillis = 900, easing = LinearEasing)),
        label = "spinnerAngle",
    )
    Canvas(modifier.size(size)) {
        val strokePx = strokeWidth.toPx()
        val arcSide = this.size.minDimension - strokePx
        val topLeft = Offset(strokePx / 2f, strokePx / 2f)
        val arcSize = Size(arcSide, arcSide)
        val center = Offset(this.size.width / 2f, this.size.height / 2f)

        drawArc(
            color = color.copy(alpha = 0.18f),
            startAngle = 0f,
            sweepAngle = 360f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(width = strokePx, cap = StrokeCap.Round),
        )
        rotate(angle, pivot = center) {
            drawArc(
                brush = Brush.sweepGradient(
                    colors = listOf(color.copy(alpha = 0f), color),
                    center = center,
                ),
                startAngle = 0f,
                sweepAngle = 300f,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = strokePx, cap = StrokeCap.Round),
            )
        }
    }
}

@Composable
fun LoadingBox(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        LoadingSpinner(size = 32.dp, strokeWidth = 3.dp)
    }
}

@Composable
fun ErrorBox(message: String, onRetry: (() -> Unit)? = null, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        if (onRetry != null) {
            Button(onClick = onRetry, modifier = Modifier.padding(top = 16.dp)) { Text("重试") }
        }
    }
}

@Composable
fun SectionHeader(title: String, modifier: Modifier = Modifier, trailing: (@Composable () -> Unit)? = null) {
    Row(
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = Color.White)
        trailing?.invoke()
    }
}

/** 评分角标用的金黄色（对齐参考图，主色蓝留着给按钮） */
private val ScoreColor = Color(0xFFF5C542)

/**
 * 海报左上角的评分角标（2026-11-08 统一）。
 *
 * 原来只有首页的 `PosterCard` 画了这个角标，媒体库墙和搜索结果都没有。
 * 样式是「黑 55% 圆角 4dp 底 + 金黄色 10sp 半粗字」，`score <= 0` 时**整个不画**
 * （服务端不给评分就是 0，别显示成 "0.0"）。
 * 位置由调用方给（一般 `Modifier.align(TopStart).padding(6.dp)`），因为各自卡片的内边距不同。
 */
@Composable
fun ScoreBadge(score: Double, modifier: Modifier = Modifier) {
    if (score <= 0) return
    Text(
        text = String.format("%.1f", score),
        style = MaterialTheme.typography.labelSmall,
        fontSize = 10.sp,
        fontWeight = FontWeight.SemiBold,
        color = ScoreColor,
        modifier = modifier
            .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(4.dp))
            .padding(horizontal = 4.dp, vertical = 1.dp),
    )
}
