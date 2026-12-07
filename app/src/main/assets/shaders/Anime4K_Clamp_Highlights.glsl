// MIT License
//
// Anime4K_Clamp_Highlights.glsl —— 修复版（可直接替换 Anime4K v4 原版同名文件）
//
// ============================ 与原版的差异 ============================
// 结构、算式、纹理名、KERNELSIZE 全部与原版一致，只改了一处：
//
//     第三段的 //!HOOK PREKERNEL   ->   //!HOOK OUTPUT
//
// 这一处就能修掉 mpv #14943（"causes darker colors when upscaling with gpu-next"）。
// 其余改动只有三个，都是防御性的，不改变"压掉过冲、不动色度"的语义：
//   · 钳制里加负值保护 max(rgb - Δ, 0)：少数像素某通道小于 Δ 时不会变成负值；
//   · 加 CLAMP_EPS 快速退出：没过冲的像素逐比特原样返回；
//   · luma 权重由 BT.601 换成 BT.709（见文件末尾说明，可一行改回）。
//
// ============================ 为什么改阶段 ============================
// 原版在 PREKERNEL 做钳制，但那一阶段是不是编码域，取决于主缩放器：
//   · dir==NOOP（着色器链自己已把画面放到目标尺寸）→ 不线性化，PREKERNEL 仍是编码域，
//     原版此时是对的；
//   · dir==UP（链的输出尺寸小于显示尺寸，libplacebo 还要再放大一次）
//     → renderer.c:2269 会先 pl_shader_linearize，PREKERNEL 落进**线性光**。
//     此时 STATSMAX（在 MAIN 的编码域算出来的）与像素不同域，比较与相减都失去意义。
//
// 实测探针（各阶段强行写固定中灰 0.5 再读回最终码值）：
//     MAIN       1x=127  4x=127
//     PREKERNEL  1x=127  4x=119   <- 119 就是 delinearize(0.5)（bt.1886 带黑位补偿）
//     OUTPUT     1x=127  4x=127
//
// 原版在 dir==UP 下的两处实际伤害（实测，320x180 -> 1280x720）：
//   ① 整幅被多套一次 linearize->delinearize 往返，而这个往返**不闭合**：
//      中灰 128 变成 120（-8 码值）。这就是"变暗"，逐像素常数偏移，
//      所以近黑、大面积平坦区（动画的天空/皮肤/纯色背景）最明显。
//   ② Δ 是在线性光里减的，反变换回来会掉到局部最大**之下**：
//      边缘过冲 153 被压到 121.9，低于真实 128 -> 暗色描边。
//
// 改到 OUTPUT 后：该阶段在 encode_target 之后（renderer.c:3079）回到编码域，
// 且已在全部缩放与色彩管理之后 —— 振铃已经产生，钳制才有对象。
// 实测同一场景：中灰仍 128，边缘过冲 153 -> 128.2（正好停在局部最大）。
//
// 为什么不能拆成两个文件：gpu-next（libplacebo）里 SAVE/BIND 的可见范围就是
// **一个 .glsl 文件**（pl_mpv_user_shader_parse 对整份文本只建一份 hook_priv，
// custom_mpv.c:1603；pass_textures 只在 pass_begin_frame 清空，renderer.c:3746）。
// 统计必须在放大前、钳制必须在放大后，两者必须同文件 —— 于是只能靠"两个阶段"分开，
// 不能靠"两个文件位置"分开。
//
// ============================== 放置位置 ==============================
// 与原版相同：放在 glsl-shaders 列表的**最前面**（统计必须看到放大前的原始画面）。
//
//     Anime4K_Clamp_Highlights.glsl : Anime4K_Restore_CNN_M.glsl : Anime4K_Upscale_CNN_x2_M.glsl : ...
//
// gpu 与 gpu-next 两个后端都可用：OUTPUT 阶段在 vo_gpu 里也存在
// （video.c:3342，背景混合之后、dither 之前），在 gpu-next 里是 renderer.c:3079。

//!DESC Anime4K-v4.0-De-Ring-Compute-Statistics
//!HOOK MAIN
//!BIND HOOKED
//!SAVE STATSMAX
//!COMPONENTS 1

#define KERNELSIZE 5 //Kernel size, must be an positive odd integer.
#define KERNELHALFSIZE 2 //Half of the kernel size without remainder. Must be equal to trunc(KERNELSIZE/2).

float get_luma(vec4 rgba) {
    return dot(vec4(0.2126, 0.7152, 0.0722, 0.0), rgba);
}

vec4 hook() {

    float gmax = 0.0;

    for (int i=0; i<KERNELSIZE; i++) {
        float g = get_luma(MAIN_texOff(vec2(i - KERNELHALFSIZE, 0)));

        gmax = max(g, gmax);
    }

    return vec4(gmax, 0.0, 0.0, 0.0);
}

//!DESC Anime4K-v4.0-De-Ring-Compute-Statistics
//!HOOK MAIN
//!BIND HOOKED
//!BIND STATSMAX
//!SAVE STATSMAX
//!COMPONENTS 1

#define KERNELSIZE 5 //Kernel size, must be an positive odd integer.
#define KERNELHALFSIZE 2 //Half of the kernel size without remainder. Must be equal to trunc(KERNELSIZE/2).

vec4 hook() {

    float gmax = 0.0;

    for (int i=0; i<KERNELSIZE; i++) {
        float g = STATSMAX_texOff(vec2(0, i - KERNELHALFSIZE)).x;

        gmax = max(g, gmax);
    }

    return vec4(gmax, 0.0, 0.0, 0.0);
}

//!DESC Anime4K-v4.0-De-Ring-Clamp
//!HOOK OUTPUT
//!BIND HOOKED
//!BIND STATSMAX

// 0 = 三通道同减 Δ：编码域内色度严格不变（与原版公式一致，默认）
// 1 = 比例缩放 rgb *= maxY/Y'：色度近似，但不会产生负值，兼容预乘 alpha
#define CLAMP_MODE 0

// 半个 8bit 码值的松弛量：STATSMAX 存进纹理后有量化/插值误差，
// 阈值太小会让暗底和纯色块被"亚码值钳制"一遍（视觉无差但白改几万像素）。
#define CLAMP_EPS 0.00196

float get_luma(vec4 rgba) {
    return dot(vec4(0.2126, 0.7152, 0.0722, 0.0), rgba);
}

vec4 hook() {

    vec4 c = HOOKED_tex(HOOKED_pos);
    float current_luma = get_luma(c);
    float new_luma = min(current_luma, STATSMAX_tex(HOOKED_pos).x);

    // 没过冲：逐比特原样返回（绝大多数像素走这条路）
    if (current_luma - new_luma <= CLAMP_EPS)
        return c;

#if CLAMP_MODE == 1
    return vec4(c.rgb * min(new_luma / max(current_luma, 1e-6), 1.0), c.a);
#else
    // This trick is only possible if the inverse Y->RGB matrix has 1 for every row...
    // (which is the case for BT.709)
    // 该式在编码域里是精确的：Y' = KrR'+KgG'+KbB'，Kr+Kg+Kb=1，
    // 三通道同减 Δ 时 Y' 恰好减 Δ，而 Cb/Cr 完全不变。
    // 负值保护：个别通道可能小于 Δ，钳到 0 而不是让它变成负值。
    return vec4(max(c.rgb - (current_luma - new_luma), vec3(0.0)), c.a);
#endif
}

// ====================== luma 权重（唯一有意的数值差异） ======================
// 原版用 BT.601：0.299 / 0.587 / 0.114
// 本版用 BT.709：0.2126 / 0.7152 / 0.0722
//
// 两者权重和都是 1，所以"同减 Δ 保色度"对两者同样严格成立；差别只在于
// STATSMAX 这个"局部最大亮度"本身更贴合 HD 动画片源（BT.709/2020）的真实 Y'。
// 用 BT.601 权重去量 BT.709 片源，饱和红/蓝的 Y 会被高估，导致钳制偏松、红色边缘
// 残留更多振铃。若你想与原版逐比特对齐做 A/B，把上面两个 get_luma 里的
// 0.2126/0.7152/0.0722 换成 0.299/0.587/0.114 即可。
