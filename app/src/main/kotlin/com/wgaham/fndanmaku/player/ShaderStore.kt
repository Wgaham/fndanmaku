package com.wgaham.fndanmaku.player

import android.content.Context
import java.io.File

/**
 * Anime4K 着色器落盘（2026-12-07，见 `docs/Anime4K 接入实施计划.md` §1）。
 *
 * 为什么必须拷贝到 `filesDir`：mpv 的 `glsl-shaders` 只吃**进程能读的绝对路径**，
 * 而 APK 里的 assets 不是文件系统路径；`/sdcard`、`Download` 又会被分区存储挡住。
 * `filesDir` 是唯一稳的位置。
 *
 * 为什么不"存在即跳过"：本项目用的是 `docs/` 里那份修复版 Clamp，
 * 如果哪天它再改一版，旧文件留在盘上就永远生效不了。所以按**安装时间戳**判断，
 * App 一升级（覆盖安装也会刷新 `lastUpdateTime`）就整目录重拷。
 */
class ShaderStore(private val context: Context) {

    private val dir = File(context.filesDir, "shaders")
    private val marker = File(dir, ".installed_at")

    /**
     * 确保 7 个文件都在盘上，返回目录。多次调用只有第一次真正 IO。
     */
    @Synchronized
    fun ensureReady(): File {
        val stamp = installStamp()
        if (dir.isDirectory && marker.readTextOrNull() == stamp) return dir

        dir.mkdirs()
        // 全量覆盖：先清掉旧的 .glsl（保留 .installed_at，最后统一写）
        dir.listFiles { f -> f.name.endsWith(".glsl") }?.forEach { it.delete() }
        context.assets.list(ASSET_DIR)?.forEach { name ->
            context.assets.open("$ASSET_DIR/$name").use { input ->
                File(dir, name).outputStream().use { input.copyTo(it) }
            }
        }
        marker.writeText(stamp)
        return dir
    }

    /**
     * 把预设展开成 `glsl-shaders` 用的绝对路径列表。
     *
     * 路径里不能包含 `:`（mpv 用它分隔多个 shader），Android 的 `filesDir`
     * 是 `/data/user/0/<pkg>/files`，包名不含冒号，安全。
     */
    fun pathsOf(preset: Anime4kPreset): List<String> {
        if (preset.shaders.isEmpty()) return emptyList()
        val base = ensureReady()
        return preset.shaders.map { File(base, it).absolutePath }
    }

    /**
     * 安装时间戳。用 `lastUpdateTime` 而不是 `versionCode`：调试覆盖装同一个 versionCode
     * 也会刷新它，改完 shader 重新打个包装上去就能立刻生效。
     */
    private fun installStamp(): String = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        "${info.lastUpdateTime}"
    }.getOrDefault("0")

    private fun File.readTextOrNull(): String? =
        if (isFile) runCatching { readText() }.getOrNull() else null

    private companion object {
        const val ASSET_DIR = "shaders"
    }
}
