# 肥牛Player

面向**飞牛影视（FNOS）**的第三方 Android 播放器，自带弹幕引擎。个人自用项目，不是飞牛官方客户端。

Kotlin + Jetpack Compose + libmpv，单 Gradle module，无 Room / Hilt / Paging。

## 功能

- **媒体库**：登录、媒体库网格、搜索、条目详情、季/集列表、页内换集
- **播放**：libmpv（`gpu-next` + MediaCodec 硬解）、倍速、字幕/音轨切换、断点续播、片尾自动连播、手势调亮度/音量/进度
- **弹幕**：弹弹play 原生通道为主、danmu_api 兜底；自绘引擎，滚动/顶部/底部、按行避让、顶部与滚动穿插占用；手动匹配可作用于整季
- **缓存**：面向 NAS 硬盘休眠设计的读取节律（2 分钟前向窗口 + 1 分钟低水位，周期性大块读）
- **本地数据**：弹幕映射/季绑定/偏移、字幕偏好，均为文件 + DataStore，无数据库

## 技术栈

| 层 | 选型 |
|---|---|
| UI | Jetpack Compose（BOM 2026.03）、Material3、Navigation3 |
| 语言 | Kotlin 2.3，coroutines / StateFlow |
| 网络 | Retrofit + OkHttp + kotlinx.serialization |
| 播放 | libmpv（`mpv-android` AAR，仅 arm64） |
| 图片 / 偏好 | Coil 3、DataStore Preferences |

## 环境要求

- Android 8.0（API 26）及以上，仅 `arm64-v8a`（硬解链路依赖 API 26 的 `AImageReader`）
- 一台开启影视服务的飞牛 NAS（本项目只对接其私有 API）
- 构建：JDK 17、Android SDK Platform 37、AGP 9.0、Gradle Wrapper

## 构建

```bash
./gradlew assembleDebug
# 产物：app/build/outputs/apk/debug/app-debug.apk
```

- debug 包名带 `.debug` 后缀，可与 release 共存
- release 签名**不写在仓库里**：在 `local.properties` 配置 `storeFile` / `storePassword` / `keyAlias` / `keyPassword`，缺省时 release 走未签名流程
- 版本号单一事实源为根目录 `version.properties`

## 使用

1. 首次启动填写 NAS 地址（形如 `http://192.168.1.10:5666`）与账号密码；
2. 弹幕默认走弹弹play 免登录通道，需要 danmu_api 时在设置里填服务地址；
3. 播放页点 ⓘ 可看缓存/解码/轨道的实时信息。

## 已知限制

- 只适配飞牛影视的私有协议，官方升级后可能失效；
- 面向内网/自建场景，未做公网访问与账号体系；
- 弹弹play 对真人电影的覆盖率较差，搜不到属数据源问题；
- 本项目与飞牛官方无关，请自备 NAS 与合法片源。

## 致谢

- [mpv](https://mpv.io/) / [mpv-android](https://github.com/mpv-android/mpv-android)
- 思源黑体（SIL Open Font License 1.1）
- [弹弹play](https://www.dandanplay.com/) 提供的弹幕数据

## 许可

[MIT License](LICENSE) © 2026 Wgaham
