package com.wgaham.fndanmaku.player

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/**
 * `docs/` 里那份**修复版**（第三段钩子在 OUTPUT 而非 PREKERNEL）。
 * 不能用上游原版：原版在 PREKERNEL 统计/钳制，Anime4K 放大后的过冲钳不到。
 *
 * 放文件顶层而不是 enum 的 companion：companion 在枚举项构造时还没初始化，
 * 引用它会编译报 `Companion object ... is uninitialized here`。
 */
private const val CLAMP = "Anime4K_Clamp_Highlights.glsl"

/**
 * Anime4K 预设（2026-12-07，见 `docs/Anime4K 接入实施计划.md` §2）。
 *
 * 5 种状态，`shaders` 的**顺序就是加载顺序**。三条硬约束：
 * 1. `Anime4K_Clamp_Highlights` 必须放在首位——它在前两个 MAIN 段统计「解码后、放大前」的
 *    画面亮度峰值，放大后才钳制会削掉花钱换来的锐度；
 * 2. `Upscale_CNN_x2_S` 在 A/B/C 里出现两次是官方设计（2x 之后再 2x），不是写重了；
 * 3. ArtCNN 走 `LUMA` 钩子，必须有 YUV 平面 → 零拷贝（`hwdec=mediacodec`）时绑不上，
 *    所以全局开关开着就固定用 `mediacodec-copy`（见 MpvController 的 init 分支）。
 *
 * 变体只保留 `_S`（快速）。S/M/L 的差别只是 CNN 层数，手机上 M/L 的收益不抵掉帧风险。
 */
enum class Anime4kPreset(
    /** 播放页按钮与面板里显示的文字 */
    val label: String,
    /** 面板里的一句话说明，面向普通用户 */
    val desc: String,
    /** 相对 `filesDir/shaders/` 的文件名，顺序 = 加载顺序 */
    val shaders: List<String>,
) {
    OFF(
        label = "关闭",
        desc = "保持原始画面",
        shaders = emptyList(),
    ),
    A(
        label = "A",
        desc = "线条强化，适合线条清楚但分辨率偏低的片源",
        shaders = listOf(
            CLAMP,
            "Anime4K_Restore_CNN_S.glsl",
            "Anime4K_Upscale_CNN_x2_S.glsl",
            "Anime4K_AutoDownscalePre_x2.glsl",
            "Anime4K_Upscale_CNN_x2_S.glsl",
        ),
    ),
    B(
        label = "B",
        desc = "柔和修复，大多数动画推荐先试这个",
        shaders = listOf(
            CLAMP,
            "Anime4K_Restore_CNN_Soft_S.glsl",
            "Anime4K_Upscale_CNN_x2_S.glsl",
            "Anime4K_AutoDownscalePre_x2.glsl",
            "Anime4K_Upscale_CNN_x2_S.glsl",
        ),
    ),
    C(
        label = "C",
        desc = "先降噪再放大，噪点、色块或压缩痕迹明显时用",
        shaders = listOf(
            CLAMP,
            "Anime4K_Upscale_Denoise_CNN_x2_S.glsl",
            "Anime4K_AutoDownscalePre_x2.glsl",
            "Anime4K_Upscale_CNN_x2_S.glsl",
        ),
    ),
    ART_CNN(
        label = "ArtCNN",
        desc = "独立训练的 AI 放大模型，模型固定，运算量较大",
        shaders = listOf(
            CLAMP,
            "Ani4Kv2_ArtCNN_C4F32_i2_CMP.glsl",
        ),
    );

    companion object {
        fun fromKey(key: String?): Anime4kPreset =
            entries.firstOrNull { it.name == key } ?: OFF
    }
}

/**
 * 设备是否具备跑 Anime4K 的后端能力（Vulkan 1.1）。
 *
 * 为什么卡在门外：这条分支要 `gpu-api=vulkan` + `gpu-context=androidvk`，
 * 没有 Vulkan 1.1 的设备上 `vo` 起不来，表现为整页黑屏而不是"滤镜不生效"。
 * 与其让用户开了之后播不了，不如开关直接置灰。
 *
 * API 29 是保守下限：更低版本上 Adreno/Mali 的 Vulkan 驱动质量不可控，
 * mpv 的 libplacebo 路径也没在这些设备上验证过。
 */
object Anime4kSupport {

    /** Vulkan 1.1 在 `FEATURE_VULKAN_HARDWARE_VERSION.version` 里的编码值 */
    private const val VULKAN_1_1 = 0x401000

    fun isSupported(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 29) return false
        val pm = context.packageManager
        val feature = pm.systemAvailableFeatures.firstOrNull {
            it.name == PackageManager.FEATURE_VULKAN_HARDWARE_VERSION
        } ?: return false
        return feature.version >= VULKAN_1_1
    }
}
