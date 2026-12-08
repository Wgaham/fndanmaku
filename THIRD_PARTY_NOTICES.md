# 第三方声明 · THIRD-PARTY NOTICES

本项目（肥牛Player）在 `app/src/main/assets/shaders/` 下随 APK 打包了 Anime4K 系列着色器。
这些文件**不是本项目原创**，版权归原作者，按各自许可分发。原文许可声明保留在每个 `.glsl`
文件头部，本文件汇总并补充说明。

---

## 1. Anime4K（bloc97）

适用文件：

- `Anime4K_Restore_CNN_S.glsl`
- `Anime4K_Restore_CNN_Soft_S.glsl`
- `Anime4K_Upscale_CNN_x2_S.glsl`
- `Anime4K_Upscale_Denoise_CNN_x2_S.glsl`
- `Anime4K_Clamp_Highlights.glsl`（**本项目修改版**，见下）

上游：<https://github.com/bloc97/Anime4K>

```
MIT License

Copyright (c) 2019-2021 bloc97
All rights reserved.

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

### 修改说明（MIT 要求标注）

`Anime4K_Clamp_Highlights.glsl` 为**修改版**：结构、算式、纹理名、`KERNELSIZE` 与原版一致，
仅把第三段的 `//!HOOK PREKERNEL` 改为 `//!HOOK OUTPUT`。

原因：原版挂在 `PREKERNEL` 阶段时，高光压制发生在放大之前，会把画面整体压暗、并在
暗部产生描边。改挂 `OUTPUT` 后作用于最终输出，观感才与原版预期一致。修改理由的完整取证见
`docs/Anime4K 接入实施计划.md` 与 `docs/Android mpv + Anime4K 接入与 Clamp 修复_工程实施文档.md`。
**不要用上游原版覆盖此文件。**

---

## 2. Anime4K_AutoDownscalePre_x2（公有领域）

文件：`Anime4K_AutoDownscalePre_x2.glsl`

```
This is free and unencumbered software released into the public domain.

Anyone is free to copy, modify, publish, use, compile, sell, or
distribute this software, either in source code form or as a compiled
binary, for any purpose, commercial or non-commercial, and by any
means.
```

---

## 3. Ani4Kv2 ArtCNN（Sirosky / Joao Chrisostomo）

文件：`Ani4Kv2_ArtCNN_C4F32_i2_CMP.glsl`

**模型权重：CC BY-NC 4.0（署名 — 非商业性使用）**
训练者 Sirosky，模型以 CC BY-NC 4.0 分发，<https://creativecommons.org/licenses/by-nc/4.0/>。

> ⚠️ **不得商用**。本项目是个人自用的开源客户端，不含任何商业分发；如果你要基于本仓库
> 二次分发商业版本，必须自行移除 ArtCNN 这一个预设（其余 A/B/C 预设只依赖 MIT 部分）。

**着色器代码：MIT License**

```
MIT License

Copyright (c) 2024 Joao Chrisostomo

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

---

## 4. 其他随包/依赖组件

| 组件 | 许可 | 说明 |
|---|---|---|
| mpv / libmpv | LGPL-2.1-or-later | `mpv-android` 的 meson 构建未开 `-Dgpl=true`，故为 LGPL 版；本项目以**未修改的动态库**形式调用，符合 LGPL 的链接要求 |
| mpv-android（`io.github.marlboro-advance:mpv-android:1.0.0`） | MIT | 仅 `MPVLib` / `BaseMPVView` 的 JNI 封装思路与预编译产物；仓库 `LICENSE` 为 MIT（Ilya Zhuravlev / sfan5） |
| 思源黑体 Source Han Sans CN | SIL Open Font License 1.1 | `assets/fonts/SourceHanSansCN-Regular.otf` |
| danmu_api | MIT | 弹幕数据源（外部服务，不随包分发） |
| NipaPlay-Reload | 见上游 | 弹弹play 中转通道（外部服务，不随包分发） |

本项目自身代码以 MIT 许可发布，见 `LICENSE`。
