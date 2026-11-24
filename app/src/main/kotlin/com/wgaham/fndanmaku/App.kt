package com.wgaham.fndanmaku

import android.app.Application
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import com.wgaham.fndanmaku.di.AppContainer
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
    }
}
