# 肥牛Player

一个全程用 Vibe Coding 写出来的**飞牛影视**第三方 Android 播放器，做它的初衷很简单：看番的时候有弹幕。

## 相比同类项目的特点

- **完整对接飞牛影视协议**：媒体库、详情、选集、播放进度、已看标记都走飞牛自己的接口，界面参考官方客户端。
- **ASS 特效字幕**：以 libmpv 为播放核心，内置 libass 字幕渲染，能还原字幕组的特效排版（定位、旋转、渐变等）。
- **弹幕**：两种来源——经 NipaPlay 中转拉弹弹play，或自建 danmu_api 直连；自绘渲染引擎，支持滚动 / 顶部 / 底部、按行避让、顶部与滚动穿插占用，手动匹配可以整季批量应用。
- **Anime4K 超分**（可选，默认关闭）：内置 Anime4K v4 与 ArtCNN 着色器，走 Vulkan 渲染后端，播放中可随时在 A / B / C / ArtCNN 之间切换，即时生效不断流。4K 片源与「软解 10bit」片源会自动跳过（详见 `DEVELOPMENT.md` §5）。

## 下载

[最新版本](https://github.com/Wgaham/fndanmaku/releases/latest)（APK 约 46 MB，仅 `arm64-v8a`）

## 技术栈

| 层 | 选型 |
| --- | --- |
| UI | Jetpack Compose（BOM 2026.03）、Material3、Navigation3 |
| 语言 | Kotlin 2.3，coroutines / StateFlow |
| 网络 | Retrofit + OkHttp + kotlinx.serialization |
| 播放 | libmpv（`mpv-android` AAR，仅 arm64） |
| 图片 / 偏好 | Coil 3、DataStore Preferences |

## 运行要求

- Android 8.0（API 26）及以上，仅 `arm64-v8a`（硬解链路依赖 API 26 的 `AImageReader`）
- 一台开启影视服务的飞牛 NAS（本项目只对接其私有 API）

## 弹幕怎么用

1. 首次启动填写 NAS 地址（形如 `http://192.168.1.10:5666`）和账号密码登录。后续计划支持 FN Connect 登录。
2. 选一条弹幕来源：
   - **中转（推荐，免搭建）**：先[下载弹弹play 客户端](https://gitee.com/xyoye/DanDanPlayForAndroid/releases)注册一个弹弹play 账号；回到本应用「设置 → 弹幕服务 → nipaplay 中转」，用同一个账号密码登录。中转网关内置，不用填地址。
   - **自建（进阶）**：自行部署 [danmu_api](https://github.com/huangxd-/danmu_api)，再在本应用「设置 → 弹幕服务 → danmu_api」里填服务地址。
   - 两条都配了会先用 danmu_api，失败再降级到中转。

## 构建

```bash
./gradlew assembleDebug
# 产物：app/build/outputs/apk/debug/app-debug.apk
```

- 环境：JDK 17、Android SDK Platform 37、AGP 9.5、Gradle 9.8.2（wrapper 已固定版本与校验和）
- debug 包名带 `.debug` 后缀，可与 release 共存
- release 签名**不写在仓库里**：在 `local.properties` 配置 `storeFile` / `storePassword` / `keyAlias` / `keyPassword`，缺省时 release 走未签名流程
- 版本号单一事实源为根目录 `version.properties`

## 致谢

- [mpv](https://mpv.io/) / [mpv-android](https://github.com/mpv-android/mpv-android)
- [bloc97/Anime4K](https://github.com/bloc97/Anime4K)：超分着色器（MIT）
- Sirosky / Joao Chrisostomo 的 **Ani4Kv2 ArtCNN**：模型权重以 **CC BY-NC 4.0** 分发，**禁止商用**
- [huangxd-/danmu_api](https://github.com/huangxd-/danmu_api)：弹幕兜底数据源
- [AimesSoft/NipaPlay-Reload](https://github.com/AimesSoft/NipaPlay-Reload)：弹弹play 中转通道
- 思源黑体（SIL Open Font License 1.1）

第三方组件的完整许可原文与修改说明见 [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md)。
其中 ArtCNN 为**非商业**许可：本项目是个人自用的免费客户端，不含任何商业分发；
二次分发商业版本时须移除 ArtCNN 预设。

## 许可

[MIT License](LICENSE) © 2026 Wgaham
