package com.wgaham.fndanmaku.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.wgaham.fndanmaku.MainNavigation
import com.wgaham.fndanmaku.di.AppContainer
import com.wgaham.fndanmaku.ui.component.LoadingBox
import com.wgaham.fndanmaku.ui.login.LoginScreen

@Composable
fun AppRoot() {
    val vm: RootViewModel = viewModel(
        factory = viewModelFactory { initializer { RootViewModel(AppContainer.repo) } }
    )
    val loggedIn by vm.loggedIn.collectAsStateWithLifecycle()

    // 需求（2026-11-02）：启动登录中可以按返回打断，直接在登录页改配置。
    // loggedIn == null 就是这个阶段（LoadingBox 在转圈）。
    BackHandler(enabled = loggedIn == null) { vm.cancelStartLogin() }

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        when (loggedIn) {
            null -> LoadingBox()
            false -> LoginScreen(onLoggedIn = vm::onLoggedIn)
            true -> MainNavigation(onLogout = vm::logout)
        }
    }
}
