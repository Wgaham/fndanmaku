package com.wgaham.fndanmaku.ui.player

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.wgaham.fndanmaku.di.AppContainer
import com.wgaham.fndanmaku.player.MpvController
import com.wgaham.fndanmaku.ui.theme.PlayerTheme
import kotlinx.coroutines.launch

class PlayerActivity : ComponentActivity() {

    private lateinit var controller: MpvController

    private val itemGuid: String by lazy { intent.getStringExtra(EXTRA_ITEM_GUID).orEmpty() }

    private val vm: PlayerViewModel by viewModels {
        viewModelFactory {
            initializer {
                PlayerViewModel(
                    applicationContext, AppContainer.repo, AppContainer.danmuRepo,
                    AppContainer.settings, AppContainer.subtitleStore, controller, itemGuid,
                )
            }
        }
    }

    /** 上一次按返回的时间（uptime），用于"连按两次退出" */
    private var lastBackAt = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        controller = MpvController(applicationContext, anime4k = AppContainer.anime4kEnabled)
        controller.ensureInit()

        // Anime4K 后端自检失败（2026-12-07）：开关要求 Vulkan 但没跑起来，此时是黑屏，
        // 用户不可能猜到原因。把全局开关关掉（下次进播放页就回默认链路）+ 说一句。
        lifecycleScope.launch {
            controller.backendFallback.collect { failed ->
                if (!failed) return@collect
                runCatching {
                    val p = AppContainer.settings.playPrefs()
                    AppContainer.settings.setPlayPrefs(p.copy(anime4k = false))
                }
                Toast.makeText(
                    this@PlayerActivity,
                    "这台设备暂时用不了 Anime4K，已为你关闭",
                    Toast.LENGTH_LONG,
                ).show()
            }
        }

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        enableEdgeToEdge()
        WindowCompat.getInsetsController(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        // 和主界面同一套逻辑：第一次返回只提示，2s 内再按才真的退出，避免播放中误触
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val now = SystemClock.elapsedRealtime()
                if (now - lastBackAt <= EXIT_WINDOW_MS) {
                    finish()
                } else {
                    lastBackAt = now
                    Toast.makeText(this@PlayerActivity, "再次返回退出播放", Toast.LENGTH_SHORT).show()
                }
            }
        })

        setContent {
            PlayerTheme {
                // 左上「←」是明确动作，直接退出；只有系统返回键/手势才走上面的二次确认
                PlayerScreen(vm = vm, controller = controller, onBack = { finish() })
            }
        }
    }

    override fun onPause() {
        // 必须在这里记：返回时首页的 onResume 通常早于本 Activity 的 onStop，
        // 记晚了首页那次刷新就拿不到"刚播的是哪一集"（2026-11-01 实测）
        AppContainer.lastPlayedGuid = itemGuid
        AppContainer.lastPlayedTs = controller.position.value.toDouble()
        super.onPause()
    }

    override fun onStop() {
        // 退到后台就暂停，顺手补一次进度（需求 C8）
        controller.setPaused(true)
        // isFinishing = 真的退出播放页（返回/左箭头），此时若已播到 95% 以上会顺带标记已看；
        // 只是切到后台（按 Home / 锁屏）不算"看完"，不标记
        vm.reportOnExit(finishing = isFinishing)
        super.onStop()
    }

    override fun onDestroy() {
        if (isFinishing) {
            controller.destroy()
        }
        // 不要在这里写 requestedOrientation：横屏是清单里 Landscape 声明的，
        // 运行时改方向会连带改到系统的"竖屏锁定"开关（2026-11-01 用户反馈）。
        super.onDestroy()
    }

    companion object {
        /** 连按返回退出的时间窗，与主界面（Navigation.kt）保持一致 */
        private const val EXIT_WINDOW_MS = 2000L

        private const val EXTRA_ITEM_GUID = "item_guid"

        fun intent(context: Context, itemGuid: String): Intent =
            Intent(context, PlayerActivity::class.java).putExtra(EXTRA_ITEM_GUID, itemGuid)
    }
}
