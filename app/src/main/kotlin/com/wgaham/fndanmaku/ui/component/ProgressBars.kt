package com.wgaham.fndanmaku.ui.component

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp

/**
 * 全应用统一的滑杆外观（2026-11-03 抽象）。
 *
 * 起源：播放页进度条原本是自绘的（M3 `Slider` 自带的轨道停靠指示线在深色页面上是一条突兀的横线），
 * 定稿为「6dp 圆角轨道 + 9dp 白色圆点」。用户随后要求弹幕面板的透明度滑杆也用同一套观感，
 * 所以把这套画法提到公共组件，**只此一份**。
 *
 * 画法约定：
 * - 轨道与圆点共用同一中心线：画布高度取圆点直径，轨道在中间画
 * - 圆点是 Canvas 上画的圆，不受画布高度裁剪，半径可以大于轨道高度
 *
 * 交互：单击直接跳、按住横向拖动实时预览（预览值给 [onPreview]，上层可让时间/百分比文字跟着走），
 * 松手才提交给 [onSeek]。
 */
@Composable
fun SeekBar(
    position: Float,
    duration: Float,
    onPreview: (Float?) -> Unit,
    onSeek: (Float) -> Unit,
) {
    val total = duration.takeIf { it > 0f } ?: 1f
    var local by remember { mutableStateOf<Float?>(null) }
    val shown = local ?: position
    val accent = MaterialTheme.colorScheme.primary

    fun valueAt(x: Float, width: Int): Float = (x / width * total).coerceIn(0f, total)

    Box(
        Modifier
            .fillMaxWidth()
            .height(SEEK_TOUCH_HEIGHT)
            .pointerInput(total) {
                detectTapGestures { offset ->
                    val v = valueAt(offset.x, size.width)
                    onPreview(v)
                    onSeek(v)
                    onPreview(null)
                }
            }
            .pointerInput(total) {
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        val v = valueAt(offset.x, size.width)
                        local = v
                        onPreview(v)
                    },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        val v = valueAt(change.position.x, size.width)
                        local = v
                        onPreview(v)
                    },
                    onDragEnd = {
                        local?.let(onSeek)
                        local = null
                        onPreview(null)
                    },
                    onDragCancel = {
                        local = null
                        onPreview(null)
                    },
                )
            },
    ) {
        Canvas(Modifier.fillMaxWidth().height(PROGRESS_THUMB_RADIUS * 2)) {
            val h = size.height
            val trackH = PROGRESS_TRACK_HEIGHT.toPx()
            val trackTop = (h - trackH) / 2f
            val radius = CornerRadius(trackH / 2f)
            drawRoundRect(TRACK_REST, Offset(0f, trackTop), Size(size.width, trackH), radius)
            val filled = size.width * (shown / total).coerceIn(0f, 1f)
            if (filled > 0f) {
                drawRoundRect(accent, Offset(0f, trackTop), Size(filled, trackH), radius)
            }
            val thumbR = PROGRESS_THUMB_RADIUS.toPx()
            drawCircle(
                color = Color.White,
                radius = thumbR,
                center = Offset(filled.coerceIn(thumbR, size.width - thumbR), h / 2f),
            )
        }
    }
}

/** 轨道粗细（播放页进度条与弹幕透明度滑杆统一） */
private val PROGRESS_TRACK_HEIGHT = 6.dp

/** 当前值圆点半径（2026-11-03 用户定稿：12dp 偏大，9dp 正好） */
private val PROGRESS_THUMB_RADIUS = 9.dp

/** 触摸区高度：比可见轨道高得多，否则手指很难按住 */
private val SEEK_TOUCH_HEIGHT = 32.dp

/** 未走完那段轨道：白色低透明度，深色页面上够清楚又不抢主色进度 */
private val TRACK_REST = Color.White.copy(alpha = 0.25f)
