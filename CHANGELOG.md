# 变更说明 · 1.9.0

> 新功能版（2026-12-08 代码完成、手测通过；2026-12-10 打 release、装机）。
> **已编译未发布**：`versionCode 25` / `versionName 1.9.0`，资产 `app-release.apk` 46.0 MiB（48,264,367 字节）。
> 版本递增用 `python tools/bump_version.py minor`（`24` → `25` / `1.8.2` → `1.9.0`）。

## 一、新增

### Anime4K 超分（可选，默认关闭）

- 内置 Anime4K v4 与 Ani4Kv2 ArtCNN 着色器（7 个 `.glsl` 随 APK 打包，首次启动释放到 `filesDir/shaders/`）。
- **入口**：设置 → 播放偏好 →「Anime4K 放大」，开启前弹四条风险确认（耗电发热 / 仅 ≤1080p /
  无法使用硬解码+ / 播放中可随时切换）。设备没有 Vulkan 1.1 时开关置灰并提示不支持。
- **播放页**：顶栏「ⓘ」左侧出现 `Anime4K` 按钮，点开是侧边面板，5 档单选：
  **关闭 / A（线条强化）/ B（柔和修复，默认）/ C（先降噪再放大）/ ArtCNN（独立 AI 模型）**。
  切换**即时生效，不黑屏、不重新缓冲、进度不跳**。
- 开启后播放链路切到 `gpu-next + vulkan(androidvk) + hwdec=mediacodec-copy,auto-safe`；
  关闭时链路与之前**完全一致**，异常时关开关即回滚。

## 二、保护规则

- **4K 及以上**：不加载滤镜，面板整体置灰并显示「4K 及以上不适用」。
- **软解 10bit 片源**：不加载滤镜，显示「软解 10bit 片源不适用」。
  原因：h264 10bit（Hi10P）没有任何手机硬解器，只能软解，软解出的 10bit 帧进 Vulkan + CNN 链会
  导致整个界面冻结（实测）。HEVC 10bit 走硬解，不受影响。
- 10bit 片源起播后约 0.3~1 秒才确认硬解并挂链，开头短暂无滤镜属正常。

## 三、其他

- 信息浮窗：Anime4K 开启时隐藏「切换解码」胶囊（Vulkan 下切回硬解码+ 必然失败）。
- 默认预设 B；打开开关时若预设停在「关闭」，自动落到 B。
- 修复：`PlayPrefs` 加字段后，调倍速会把 Anime4K 开关重置成关闭。
- 体积：`assets/shaders` 增加约 1 MB（ArtCNN 模型占大头）；release APK 从 45.7 MB 涨到 **46.0 MB**。

---

# 变更说明 · 1.8.2

> 修复版（2026-12-04），**已发布**（tag `v1.8.2`，Release 资产 `fnDanmaku-1.8.2.apk` 45.7 MB，手测 6 项全通过）。
> 改动来自 `b70562b`（解码档位切换 + 校准按钮 + 位深）
> 与 `d2eac3a`（详情页续播对齐首页）。
> 版本：`versionCode 24` / `versionName 1.8.2`（`python tools/bump_version.py patch`）。

## 一、新增

### 播放信息浮窗：临时切换解码档位
- 「播放 → 解码方式」行尾新增「切换解码」，点整行按**当前实际档位**降一级：
  `硬解码+`（mediacodec）→ `硬解码`（mediacodec-copy）→ `软解码`（cpu）→ 回 `硬解码+`。
- 三档都保留自动降级：`mediacodec,mediacodec-copy,auto-safe` / `mediacodec-copy,auto-safe` / `no`。
  第二档只摘掉 direct、仍留 `auto-safe`，手动降级只收窄范围，不关掉 mpv 的自救能力。
- 切换走 `video-reload`，不动播放位置、demux 缓存和暂停态；**不持久化**，退出播放页回默认链路。
- 用途只有一个：解码器不报错但画面错（绿屏 / 花屏 / 色块），自动降级链管不到这种。

## 二、修正

### 详情页「继续观看」对齐首页口径
- 续播目标改为取 `play/list` 里属于本剧的**第一条**（服务端最近播放顺序 + 本地刚播那条顶到第一），
  不再用"本季集号最大的有进度集"。
- 修掉：播完一集（95% 自动标记会清空 `ts`）后按钮退回更早那集的老毛病。
- 默认季改为优先「继续观看」那条所在的季：多季剧从媒体库进入也会停在正在追的那季。

### 解码方式命名与位深
- 三档显示统一为 `硬解码+` / `硬解码` / `软解码`（原为 HW+ / HW copy / 软解）。
- 删除 HW+ 下从 `video-codec` profile 名反推位深的兜底，只按真实 `pixelformat` 判定，
  拿不到就整行不显示（profile 只描述编码档次，与实际输出位深经常对不上）。

## 三、界面调整

- 弹幕「校准」与字幕「偏移」的 ± 改为「延后 / 提前」，读数改为 `提前0.5s / 延后0.5s / 0.0s`。
  两处底层符号本来相反（弹幕 shift 越大越提前、字幕 sub-delay 正值才是延后），改成文字后不用再猜方向。
- `AdjustRow` 参数 `onMinus/onPlus` 改为 `onLeft/onRight`，新增 `leftLabel/rightLabel`、`valueWidth`。

## 四、注释更正

- `DanmakuPlanner` / `PlayerViewModel.danmuShift` / `docs/danmu-api.md`：原写"shift>0 表示弹幕整体延后"
  与公式 `timeSec - shift` 相反，已改正。
- `docs/danmu-api.md`：校准值持久化粒度由"番剧+季"更正为单集 `itemGuid`（与 `shifts.json` 一致）。

---

# 变更说明 · 1.8.1

> 修复版（2026-12-01），不改变既有功能语义，只补数据准确性与视觉一致性。
> 版本已递增：`versionCode 23` / `versionName 1.8.1`（`python tools/bump_version.py patch`）。

## 一、修正

### 播放页选集浮窗：状态显示 + 数据不再过期
- 每集那一行的底部改为「时长 + 状态」两段，状态占原来「播放中」的位置。
- 优先级：**播放中**（当前集，主色）> **已观看**（`watched == 1`）> **已看 45%**（`ts / duration` 四舍五入取整）> **未观看**。
- 颜色按信息价值分层：播放中=主色，有进度=白 0.75，已观看=白 0.55，未观看=白 0.45。
- **浮窗每次打开都重新拉一次** `episode/list`：本地快照在连播多集后必然过期（刚看完的那集会一直显示「未观看」）。
  刷新是静默的——不清空列表、不转圈，回来后按"正在播的那一集"重算下标，失败就保持原样。

## 二、视觉调整

### 单集已看角标
- 位置从封面左上角移到**右上角**（右下是清晰度角标、底边是进度条）。
- 未看态由「空洞圆圈」改为**空心圆 + 半透明勾**，与播放按钮右侧的整季按钮同一套「圆 + 对勾」语汇；
  已看仍为主色实心圆 + 反色勾。

## 三、行为说明（不是 bug）

- 标记已看会清空该集进度，取消不恢复（服务端语义）；因此取消后进度条不会回来。
- 浮窗里的状态是"服务端当前值"，不是播放器内存里的位置：当前集刻意显示「播放中」而不报百分比。

## 四、文件

| 文件 | 改动 |
|---|---|
| `ui/player/PlayerScreen.kt` | 选集浮窗状态文案与颜色、打开时触发刷新 |
| `ui/player/PlayerViewModel.kt` | `PlayerUiState.seasonGuid` + `refreshEpisodes()` |
| `ui/detail/DetailScreen.kt` | 单集角标移到右上角、未看态加勾 |

## 五、验证

用户手测通过（2026-12-01）：已看标记、自动标记、退出后刷新、选集浮窗状态、缓存节律、断流恢复、电影弹幕、R8 release 共 10 项。

---

# 变更说明 · 1.8.0

> 基线提交：`26796f3`（1.7.9）。本文覆盖该提交之后的**全部改动**。
> 版本已递增：`versionCode 22` / `versionName 1.8.0`（`python tools/bump_version.py minor`，2026-11-29）。
> release 产物：`app/build/outputs/apk/release/app-release.apk`，**45.7 MB**，已签名并装机冒烟通过。

---

## 一、新增功能

### 1. 详情页「整季已看」开关
- 播放按钮右侧新增 46dp 圆钮：未看是空心圆 + 灰勾，已看是主色实心圆 + 白勾。
- 点未看 → 弹确认框（该操作会**清空本季每集的播放进度且不可恢复**）→ `POST api/v1/item/watched` 传**季 guid**，服务端一次性级联到全部集，不是客户端逐集循环。
- 点已看 → 直接 `DELETE` 同接口取消（不弹框，只是把 `watched` 置 0）。
- 「已看」判定 = 当前季**全部集** `watched == 1`。服务端不聚合季级状态（`season/list` 的 `watched` 恒 0），只能按集列表自己算，所以切季、刷新集列表后这个状态会自动跟着变。
- 电影/单集没有「季」这一层，不显示该按钮。

### 2. 选集卡片「单集已看」角标
- 位置：封面**左上角**（右下是清晰度角标、底边是进度条，左上唯一空位）。不动行高，也不动「只有封面能起播」的既有交互。
- 两态：未看 = 半透明黑底 + 白色细圆环（22dp，常驻显示，保证可发现）；已看 = 主色实心圆 + 白勾。
- 已看的整体识别：封面压 45% 黑罩 + 集名转灰 + 不画进度条（标记会清空 `ts`，本来就没有进度）。
- 触控热区 36dp，压在封面上层且自己消费点击，不会连带起播。
- 点击直接切换，**不弹确认框**（只清这一集；整季才弹）。请求中只禁用被点的那一张卡，`Set<String>` 记 per-guid 状态。
- 标记成功后做**局部更新**（`watched` / `ts`），不重拉整季列表，避免整行重组闪烁。

### 3. 播到 95% 自动标记已看（对齐官方客户端）
三个触发点，判据 `position ≥ duration × 0.95`：
- **播放结束**：先停上报循环再标记，避免 15s 上报循环把 `ts` 写回去，产生「已看但有进度」的组合（官方从不产生）。
- **切换下一集 / 选集浮窗换集**：先补报进度，再按旧 guid 判断是否标记。
- **退出播放页**（`isFinishing`）：进度上报与标记在同一个协程里顺序执行，防并发「先清后写」。

切到后台（按 Home / 锁屏）不算退出，不标记。只对**集** guid 调，绝不对季/剧 guid 调。

### 4. 播放退出后自动刷新
- 详情页：返回后对应集的进度条与已看状态立即更新。
- 首页「继续观看」：返回后第一张卡换成刚看的剧、进度位置正确。
- 根因是退出时的两笔写入（`play/record` + 95% 标记）在 `onStop` 的 IO 协程里异步发出，而 `ON_RESUME` 几乎总是先到，拿到的是退出前的数据。新增 `AppContainer.playbackWrites` 作为「两笔都写完」的信号，两个页面都订阅它；`ON_RESUME` 保留作兜底。
- 首页仍保留 `promoteLastPlayed()` 本地兜底（服务端 `play/list` 排序有延迟，用刚播的那集顶到第一位）。

---

## 二、界面调整

| 调整 | 说明 |
|---|---|
| 底部标签「首页」→「影视」 | 只改文案，页面与路由仍是 `HomeScreen` / `HomeKey` |
| 已看图标统一为对勾 | 整季按钮由 `Visibility` 眼睛改为 `Icons.Filled.Check`，与单集角标同一套语汇 |

---

## 三、问题修复

1. **点「取消已看」必崩**：`@DELETE` 声明为无 body，带 `@Body` 时 Retrofit 运行期抛 `Non-body HTTP method cannot contain @Body`。而飞牛这个接口取消已看也必须带 body（签名按 body 的 md5 算），改用 `@HTTP(method = "DELETE", hasBody = true)`。
2. **从播放页返回不刷新**：见上文「播放退出后自动刷新」。

---

## 四、构建与工程

| 项 | 变化 |
|---|---|
| R8 | release `isMinifyEnabled = true` + `isShrinkResources = true`，新建 `app/proguard-rules.pro`（`is.xyz.mpv.**` 整包 keep + native 方法名 keep） |
| release 体积 | 53.8 MB → 47.9 MB（开 R8）→ **45.7 MB**（升 AGP 后新版 R8 裁得更狠） |
| 新依赖 | `androidx.compose.material:material-icons-extended`（BOM 管理）。debug 全量进包 58.4 → 65.0 MB，release 靠 R8 裁净 |
| AGP | 9.0.1 → **9.5.3** |
| Gradle | 9.1.0 → **9.8.2**（wrapper 已固定 `distributionSha256Sum`，与官方校验和一致） |
| 新增脚本 | `tools/fix_sdk_xml_version.py`（AGP < 9.2 时期的临时修法，现已退休，保留备用） |

**为什么升工具链**：构建时那条 `SDK XML versions up to 3 but ... version 4` 警告来自 AGP 内嵌的 `sdklib`——9.0.1 带 32.0.1，只认 schema v3；**sdklib 32.2.0（AGP 9.2.0）起**才支持 v4/v5。升到 9.5.3 后警告消失，SDK 的 `package.xml` 保持 cmdline-tools 写出的原样不动。
（AGP 9.6.0 在 2026-11 只有 alpha，未采用。）

**验证**：debug / release 均构建通过；release 签名证书不变；release 装机启动无 crash；dex 里 `is/xyz/mpv/MPVLib` 仍保留 36 处（R8 keep 生效）。

---

## 五、行为说明（不是 bug）

- **标记已看会清空播放进度**，取消标记**不恢复**。这是服务端语义：`watched` 与 `ts` 完全独立，`ts` 只能由 `play/record` 重新写入。整季标记会一次清空整季所有集的进度。
- 因此单集「取消已看」后，进度条不会回来，卡片显示为「未看且无进度」。
- 整季标记有二次确认框；单集标记没有（影响面只有一集）。

---

## 六、文件清单

| 文件 | 改动 |
|---|---|
| `data/fnos/Dto.kt` | 新增 `WatchedReq` |
| `data/fnos/FnosApi.kt` | 新增 `item/watched` 的 POST / DELETE（DELETE 带 body） |
| `data/fnos/FnosRepo.kt` | 新增 `setWatched(guid, watched)` |
| `di/AppContainer.kt` | 新增 `playbackWrites: MutableStateFlow<Int>` 写入完成信号 |
| `ui/player/PlayerViewModel.kt` | 95% 自动标记、`reportOnExit(finishing)`、写完自增信号 |
| `ui/player/PlayerActivity.kt` | `onStop` 传 `isFinishing` |
| `ui/detail/DetailViewModel.kt` | `seasonWatched` 派生、`setSeasonWatched`、`setEpisodeWatched`、`refreshEpisodes` 切季守卫 |
| `ui/detail/DetailScreen.kt` | 整季按钮、单集角标、订阅刷新信号 |
| `ui/home/HomeScreen.kt` | 订阅刷新信号，刷新「继续观看」 |
| `Navigation.kt` | 底部标签「首页」→「影视」 |
| `app/build.gradle.kts` | 开 R8、加图标库依赖 |
| `app/proguard-rules.pro` | 新建 |
| `gradle/libs.versions.toml` | AGP 9.5.3 |
| `gradle/wrapper/gradle-wrapper.properties` | Gradle 9.8.2 + 校验和 |
| `tools/fix_sdk_xml_version.py` | 新建（已退休） |
| `README.md` / `DEVELOPMENT.md` / `TASKS.md` | 环境要求、工具链表、任务与手测清单 |

> `docs/fnos-protocol.md` §4 补充了 `watched` / `ts` 的实证语义（该目录不进仓库）。

---

## 七、待手测（9 条）

| 编号 | 一句话 |
|---|---|
| `HDD-SLEEP-2MIN` | 缓存「2:00 ⇄ 1:30」锯齿、约 30 秒一次读盘尖峰 |
| `MOVIE-DANMU` | 电影标题不再「A · A」、电影能匹配到弹幕 |
| `FAKE-EOF` / `STALL-RECOVER` | 长暂停后不误弹下一集、断流能自愈 |
| `DETAIL-WATCHED` | 整季勾选 → 全季变已看、进度清零；再点取消 |
| `R8-ENABLE` | release 包全链路回归（登录/浏览/详情/播放/弹幕/设置） |
| `AUTO-WATCHED` | 95% 以上退出 / 播完 / 换集三个触发点 |
| `DETAIL-REFRESH` | 播放退出 → 详情页进度与已看立即更新 |
| `HOME-REFRESH` | 播放退出 → 首页「继续观看」第一张与进度正确 |
| `EPISODE-WATCHED` | 单集角标两态切换、整季按钮联动、电影页也可点 |
