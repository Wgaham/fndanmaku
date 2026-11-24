package com.wgaham.fndanmaku

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.wgaham.fndanmaku.ui.AppRoot
import com.wgaham.fndanmaku.ui.theme.PlayerTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 应用恒定暗色主题（PlayerTheme 的 darkTheme 恒 true），但无参 enableEdgeToEdge() 是按
        // **系统**深浅色决定状态栏图标亮暗的：系统处于浅色模式时给的是深色图标，压在近黑的
        // 背景（#101416）上几乎看不见（2026-11-06 用户反馈"状态栏文字看不清"）。
        // SystemBarStyle.dark 的语义是"栏下面是暗色内容"→ 用浅色（白）图标；状态栏仍透明，
        // 由页面自己画内容（首页 TopAppBar 透明、详情页大图会顶到状态栏）。
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        setContent {
            PlayerTheme {
                AppRoot()
            }
        }
    }
}
