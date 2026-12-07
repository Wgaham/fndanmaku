package com.wgaham.fndanmaku.data.store

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

/** 一套服务器配置。id 用规范化后的地址，天然去重 */
@Serializable
data class ServerCfg(
    val id: String = "",
    val name: String = "",
    val url: String = "",
    val username: String = "",
    val password: String = "",
    val token: String = "",
)

/** 弹幕外观偏好（DEVELOPMENT.md §6.6）。改任一项都要重新转 ASS */
@Serializable
data class DanmuPrefs(
    /** 配置版本：<1 是"字号默认 72"那版，读到时重置成新默认 48（见 PlayerViewModel.init） */
    val prefsVersion: Int = 0,
    val enabled: Boolean = true,
    val fontSize: Int = 48,
    val opacity: Float = 1f,
    /** 顶部固定弹幕开关 */
    val topEnabled: Boolean = true,
    /** 底部固定弹幕开关 */
    val bottomEnabled: Boolean = true,
    val areaRatio: Float = 1f,
    val density: Int = 30,
)

/**
 * 字幕外观偏好（2026-11-02）。两项都是 mpv 的运行时属性，改完立刻生效、不需要重载字幕。
 * SRT 走 `sub-font-size` 类覆盖，ASS 只能整体缩放（`sub-scale`），所以这里存的是**倍率**不是绝对字号。
 */
@Serializable
data class SubPrefs(
    /** 字号倍率，1.0 = 保持原样（0.5–2.0） */
    val fontScale: Float = 1f,
    /** 纵向位置，100 = 原位置，>100 往下（只对纯文本字幕有效，ASS 由脚本的 \pos/MarginV 决定） */
    val pos: Float = 100f,
)

/**
 * 播放偏好（E1，2026-11-03）：起播时的默认倍速与自动连播开关。
 * 倍速只作为**起播初值**，播放页里改倍速不回写这里（用户当下调的是这一集的手感）。
 */
@Serializable
data class PlayPrefs(
    val defaultSpeed: Float = 1f,
    /** C6 自动连播：关掉后播完停在最后一帧，不倒计时 */
    val autoNext: Boolean = true,
    /**
     * Anime4K 全局开关（2026-12-07）。开 = 播放器走 `gpu-next + vulkan + mediacodec-copy`，
     * 并加载 [anime4kPreset] 对应的着色器链。
     *
     * 只在 `MPVLib.init` 前读一次（`vo`/`gpu-api`/`hwdec` 都是 init 前选项），
     * 所以这个开关在设置页里改，不适合在播放中切换；播放中的切换只改预设。
     */
    val anime4k: Boolean = false,
    /** 上次选的预设（`Anime4kPreset.name`），关闭时也留着，下次打开沿用。默认 B（2026-12-08 用户改定） */
    val anime4kPreset: String = "B",
)

/**
 * 弹弹play 中转配置（2026-11-05）：
 * - nipaplay 中转：只需弹弹play账号密码，登录换 token
 *
 * 网关地址**不做配置项**：中转就是 nipaplay 自己搭的服务，地址在 `DdpSource` 里写死
 * （主线路 + 明文备线路）。免登录镜像已删除（国内不可用，见 `docs/dandanplay-native.md` §6）。
 * 也没有开关：**填了账号密码就参与**，没填就跳过。
 */
@Serializable
data class DdpAccount(
    val username: String = "",
    val password: String = "",
) {
    /** 账号密码都填了才算配好 */
    val configured: Boolean get() = username.isNotBlank() && password.isNotBlank()
}

/**
 * DataStore 设置层。个人项目，token 明文存（docs/DEVELOPMENT.md §1.3 不做清单）。
 */
class Settings(context: Context) {

    companion object {
        /** danmu_api 的默认 TOKEN（docs/danmu-api.md §1） */
        const val DEFAULT_DANMU_TOKEN = "87654321"
    }

    private val store = context.applicationContext.dataStore
    private val json = Json { ignoreUnknownKeys = true }

    private val serversKey = stringPreferencesKey("servers")
    private val currentKey = stringPreferencesKey("current_server")
    private val danmuUrlKey = stringPreferencesKey("danmu_url")
    private val danmuTokenKey = stringPreferencesKey("danmu_token")
    private val danmuPrefsKey = stringPreferencesKey("danmu_prefs")
    private val ddpAccountKey = stringPreferencesKey("ddp_account")
    private val subPrefsKey = stringPreferencesKey("sub_prefs")
    private val playPrefsKey = stringPreferencesKey("play_prefs")

    /** 一次性迁移标记：Anime4K 默认预设由 A 改成 B（2026-12-08） */
    private val anime4kDefaultBKey = booleanPreferencesKey("anime4k_default_b")

    val servers: Flow<List<ServerCfg>> = store.data.map { prefs ->
        prefs[serversKey]?.let {
            runCatching { json.decodeFromString<List<ServerCfg>>(it) }.getOrDefault(emptyList())
        } ?: emptyList()
    }

    val currentServer: Flow<ServerCfg?> = store.data.map { prefs ->
        val list = prefs[serversKey]?.let {
            runCatching { json.decodeFromString<List<ServerCfg>>(it) }.getOrDefault(emptyList())
        } ?: emptyList()
        list.firstOrNull { it.id == prefs[currentKey] }
    }

    val loggedIn: Flow<Boolean> = currentServer.map { !it?.token.isNullOrBlank() }

    suspend fun currentServerOnce(): ServerCfg? = currentServer.first()

    suspend fun upsert(server: ServerCfg) {
        store.edit { prefs ->
            val list = prefs[serversKey]?.let {
                runCatching { json.decodeFromString<List<ServerCfg>>(it) }.getOrDefault(emptyList())
            } ?: emptyList()
            val next = list.filterNot { it.id == server.id } + server
            prefs[serversKey] = json.encodeToString(next)
            prefs[currentKey] = server.id
        }
    }

    /** 弹幕服务配置：host:port + TOKEN（默认 87654321） */
    val danmuConfig: Flow<Pair<String, String>> = store.data.map { prefs ->
        (prefs[danmuUrlKey] ?: "") to (prefs[danmuTokenKey] ?: DEFAULT_DANMU_TOKEN)
    }

    suspend fun danmuConfigOnce(): Pair<String, String> = danmuConfig.first()

    suspend fun setDanmuConfig(url: String, token: String) {
        store.edit {
            it[danmuUrlKey] = url.trim()
            it[danmuTokenKey] = token.trim()
        }
    }

    /** 弹弹play 通道（中转账号 / 网关），见 [DdpAccount] */
    suspend fun ddpAccountOnce(): DdpAccount {
        val raw = store.data.first()[ddpAccountKey] ?: return DdpAccount()
        return runCatching { json.decodeFromString<DdpAccount>(raw) }.getOrDefault(DdpAccount())
    }

    suspend fun setDdpAccount(account: DdpAccount) {
        store.edit { it[ddpAccountKey] = json.encodeToString(account) }
    }

    /** 弹幕外观偏好：整块存成一段 JSON，省得一个字段一个 key */
    val danmuPrefs: Flow<DanmuPrefs> = store.data.map { prefs ->
        prefs[danmuPrefsKey]?.let {
            runCatching { json.decodeFromString<DanmuPrefs>(it) }.getOrNull()
        } ?: DanmuPrefs()
    }

    suspend fun danmuPrefsOnce(): DanmuPrefs = danmuPrefs.first()

    suspend fun setDanmuPrefs(prefs: DanmuPrefs) {
        store.edit { it[danmuPrefsKey] = json.encodeToString(prefs) }
    }

    /** 字幕外观偏好（全局，两份字段一起存） */
    suspend fun subPrefs(): SubPrefs {
        val raw = store.data.first()[subPrefsKey] ?: return SubPrefs()
        return runCatching { json.decodeFromString<SubPrefs>(raw) }.getOrDefault(SubPrefs())
    }

    suspend fun setSubPrefs(prefs: SubPrefs) {
        store.edit { it[subPrefsKey] = json.encodeToString(prefs) }
    }

    /** 播放偏好（默认倍速 + 自动连播开关） */
    suspend fun playPrefs(): PlayPrefs {
        val raw = store.data.first()[playPrefsKey] ?: return PlayPrefs()
        return runCatching { json.decodeFromString<PlayPrefs>(raw) }.getOrDefault(PlayPrefs())
    }

    /**
     * 播放偏好的**订阅**版（2026-12-07）。`App` 启动时收一份快照给播放器用——
     * Anime4K 的 `vo`/`gpu-api`/`hwdec` 都是 init 前选项，播放页没机会去 `await` 一次读盘。
     */
    val playPrefsFlow: Flow<PlayPrefs> = store.data.map { prefs ->
        prefs[playPrefsKey]?.let {
            runCatching { json.decodeFromString<PlayPrefs>(it) }.getOrNull()
        } ?: PlayPrefs()
    }

    suspend fun setPlayPrefs(prefs: PlayPrefs) {
        store.edit { it[playPrefsKey] = json.encodeToString(prefs) }
    }

    /**
     * 一次性迁移：把存着的 `anime4kPreset = "A"` 改成 `"B"`（2026-12-08 用户改定默认 B）。
     *
     * 为什么需要：默认值只对"没存过"的安装生效，而这台机器上已经因为开开关写过一次 A。
     * 只迁 A（B/C/ArtCNN/OFF 都是用户明确选的，不动）。跑一次就置标记，之后再不干预。
     */
    suspend fun migrateAnime4kDefaultPreset() {
        if (store.data.first()[anime4kDefaultBKey] == true) return
        val raw = store.data.first()[playPrefsKey]
        val p = raw?.let { runCatching { json.decodeFromString<PlayPrefs>(it) }.getOrNull() }
        if (p != null && p.anime4kPreset == "A") setPlayPrefs(p.copy(anime4kPreset = "B"))
        store.edit { it[anime4kDefaultBKey] = true }
    }

    suspend fun clearToken(id: String) {
        store.edit { prefs ->
            val list = prefs[serversKey]?.let {
                runCatching { json.decodeFromString<List<ServerCfg>>(it) }.getOrDefault(emptyList())
            } ?: emptyList()
            prefs[serversKey] = json.encodeToString(list.map { if (it.id == id) it.copy(token = "") else it })
        }
    }
}
