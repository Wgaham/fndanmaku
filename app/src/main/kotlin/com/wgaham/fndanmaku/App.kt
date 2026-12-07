package com.wgaham.fndanmaku

import android.app.Application
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import com.wgaham.fndanmaku.di.AppContainer
import com.wgaham.fndanmaku.player.Anime4kPreset
import com.wgaham.fndanmaku.player.Anime4kSupport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        AppContainer.init(this)
        // 启动时后台清一次 14 天前的弹幕缓存文件（DanmuStore.cleanExpiredCache）：
        // 那些文件只在读取时受 24h TTL 约束，自己不会消失，攒多了白占 filesDir
        CoroutineScope(Dispatchers.IO).launch { AppContainer.danmuStore.cleanExpiredCache() }
        // 海报要带 Authx 头，图片复用带签名的 OkHttpClient（docs/AGENTS.md §5）
        SingletonImageLoader.setSafe { context ->
            ImageLoader.Builder(context)
                .components {
                    add(OkHttpNetworkFetcherFactory(callFactory = { AppContainer.client }))
                }
                .build()
        }
        // Anime4K 的设置快照（2026-12-07）：播放器的 vo/gpu-api/hwdec 必须在 MPVLib.init 前定，
        // 而 init 在 PlayerActivity.onCreate 里同步发生，等不了磁盘读。这里订阅一次，
        // 顺带把着色器释放到 filesDir（~1MB，只在新装/升级后的第一次启动真正拷）。
        CoroutineScope(Dispatchers.IO).launch {
            // 先把旧的 A 迁成 B（2026-12-08 默认预设改定），再订阅快照
            runCatching { AppContainer.settings.migrateAnime4kDefaultPreset() }
            AppContainer.settings.playPrefsFlow.collect { prefs ->
                AppContainer.anime4kPreset = Anime4kPreset.fromKey(prefs.anime4kPreset)
                AppContainer.anime4kEnabled = prefs.anime4k && Anime4kSupport.isSupported(this@App)
                // 着色器只做落盘（首次安装/升级后拷一次）；**挂链由播放页在拿到片源信息后决定**
                // ——Hi10P 和 4K 不能挂，见 PlayerViewModel.applyAnime4kChain
                runCatching { AppContainer.shaderStore.ensureReady() }
            }
        }
    }
}
