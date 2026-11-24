package com.wgaham.fndanmaku.data.store

import android.content.Context
import coil3.SingletonImageLoader
import java.io.File

/**
 * E1 缓存清理（2026-11-03）：只清「可再生」的三块，**不动**弹幕映射与季绑定。
 *
 * - 海报磁盘缓存（Coil）
 * - 外挂字幕临时文件（cacheDir/ext_subs）
 * - 弹幕 JSON 缓存（filesDir/danmu/cache）
 *
 * mapping.json / season_bindings.json / shifts.json 是用户的手工匹配成果，清掉要重新搜一遍，不算缓存。
 */
class CacheCleaner(private val context: Context) {

    private val danmuCacheDir = File(File(context.filesDir, "danmu"), "cache")
    private val extSubDir = File(context.cacheDir, "ext_subs")

    /** 三块缓存合计大小，给「清理缓存」右侧显示 */
    fun sizeBytes(): Long =
        danmuCacheDir.sizeRecursively() + extSubDir.sizeRecursively() + imageBytes()

    /** 清理；返回文件部分释放的字节数（Coil 的释放量拿不到，不参与这个数） */
    fun clear(): Long {
        val freed = danmuCacheDir.sizeRecursively() + extSubDir.sizeRecursively()
        runCatching { danmuCacheDir.deleteRecursively() }
        runCatching { extSubDir.deleteRecursively() }
        runCatching { SingletonImageLoader.get(context).diskCache?.clear() }
        return freed
    }

    private fun imageBytes(): Long =
        runCatching { SingletonImageLoader.get(context).diskCache?.size ?: 0L }.getOrDefault(0L)

    private fun File.sizeRecursively(): Long =
        if (!exists()) 0L else walkBottomUp().filter { it.isFile }.sumOf { it.length() }

    companion object {
        fun formatSize(bytes: Long): String = when {
            bytes <= 0L -> "0 B"
            bytes >= 1024L * 1024L -> "%.1f MB".format(bytes / 1024.0 / 1024.0)
            bytes >= 1024L -> "${bytes / 1024} KB"
            else -> "$bytes B"
        }
    }
}
