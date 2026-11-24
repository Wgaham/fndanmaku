package com.wgaham.fndanmaku.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.wgaham.fndanmaku.data.fnos.FnosRepo
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

/**
 * 冷启动的登录判定（A3 的启动分支）。
 *
 * 2026-11-02 起不再"有本地 token 就直接进首页"，而是**拿本地存的账号密码真打一次 /login**：
 * token 会过期，本地那份可能早就作废，直接进首页只会看到一片请求失败。
 * 换新 token 顺便保证局域网切换服务器后第一次进来就是对的。
 *
 * 这个启动登录**可以按返回打断**（需求 2026-11-02）：连不上的地址会等满 10s，
 * 用户想马上换一台服务器配置，不该被这次尝试卡住。打断后落在登录页，配置可自由改。
 */
class RootViewModel(private val repo: FnosRepo) : ViewModel() {

    /** null = 还在判断中（启动登录进行中）；true = 进主页；false = 进登录页 */
    private val _loggedIn = MutableStateFlow<Boolean?>(null)
    val loggedIn: StateFlow<Boolean?> = _loggedIn.asStateFlow()

    private var startJob: Job? = null

    init {
        startLogin()
    }

    private fun startLogin() {
        startJob = viewModelScope.launch {
            // 没有本地配置就别白跑一次网络请求，直接给登录页
            val cfg = runCatching { repo.restoreSession() }.getOrNull()
            if (cfg == null || cfg.token.isBlank() || cfg.username.isBlank() || cfg.password.isBlank()) {
                _loggedIn.value = false
                return@launch
            }
            try {
                repo.login(cfg.url, cfg.username, cfg.password)
                _loggedIn.value = true
            } catch (e: CancellationException) {
                // 用户按返回打断：停在登录页，等他自己改配置重登
                _loggedIn.value = false
                throw e
            } catch (e: Exception) {
                // 换 token 失败（服务挂了/token 服务端已注销）：退回登录页给可读提示
                _loggedIn.value = false
            } finally {
                startJob = null
            }
        }
    }

    fun onLoggedIn() {
        _loggedIn.value = true
    }

    /** 启动登录中按返回：打断它，落到登录页 */
    fun cancelStartLogin() {
        if (startJob?.isActive == true) {
            startJob?.cancel()
            startJob = null
            _loggedIn.value = false
        }
    }

    fun logout() {
        viewModelScope.launch {
            repo.logout()
            _loggedIn.value = false
        }
    }
}
