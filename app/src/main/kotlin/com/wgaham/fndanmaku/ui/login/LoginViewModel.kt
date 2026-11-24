package com.wgaham.fndanmaku.ui.login

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.wgaham.fndanmaku.data.fnos.FnosException
import com.wgaham.fndanmaku.data.fnos.FnosRepo
import com.wgaham.fndanmaku.data.store.ServerCfg
import com.wgaham.fndanmaku.data.store.Settings
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException
import java.net.UnknownHostException
import java.net.ConnectException

data class LoginUiState(
    val url: String = "",
    val username: String = "",
    val password: String = "",
    val servers: List<ServerCfg> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
)

class LoginViewModel(
    private val repo: FnosRepo,
    private val settings: Settings,
) : ViewModel() {

    private val _state = MutableStateFlow(LoginUiState())
    val state: StateFlow<LoginUiState> = _state.asStateFlow()

    /** 正在跑的登录请求；返回键打断时靠它 cancel */
    private var loginJob: Job? = null

    init {
        viewModelScope.launch {
            val saved = settings.servers.first()
            val current = saved.firstOrNull { it.id == settings.currentServerOnce()?.id } ?: saved.firstOrNull()
            _state.update {
                it.copy(
                    servers = saved,
                    url = current?.url ?: "",
                    username = current?.username ?: "",
                    password = current?.password ?: "",
                )
            }
        }
    }

    fun onUrlChange(v: String) = _state.update { it.copy(url = v, error = null) }
    fun onUsernameChange(v: String) = _state.update { it.copy(username = v, error = null) }
    fun onPasswordChange(v: String) = _state.update { it.copy(password = v, error = null) }

    fun selectServer(cfg: ServerCfg) = _state.update {
        it.copy(url = cfg.url, username = cfg.username, password = cfg.password, error = null)
    }

    fun submit(onSuccess: () -> Unit) {
        val s = _state.value
        if (s.loading) return
        if (s.url.isBlank()) {
            _state.update { it.copy(error = "请填写服务器地址") }
            return
        }
        _state.update { it.copy(loading = true, error = null) }
        loginJob = viewModelScope.launch {
            try {
                repo.login(s.url, s.username.trim(), s.password)
                _state.update { it.copy(loading = false) }
                onSuccess()
            } catch (e: CancellationException) {
                // 用户按返回打断：不是错误，状态由 cancelLogin() 收拾
                throw e
            } catch (e: FnosException) {
                _state.update { it.copy(loading = false, error = readable(e.code, e.message)) }
            } catch (e: UnknownHostException) {
                _state.update { it.copy(loading = false, error = "找不到服务器，检查地址或网络") }
            } catch (e: ConnectException) {
                _state.update { it.copy(loading = false, error = "连接被拒绝，检查端口（默认 5666）") }
            } catch (e: Exception) {
                _state.update { it.copy(loading = false, error = "登录失败：${e.message ?: "未知错误"}") }
            } finally {
                loginJob = null
            }
        }
    }

    /**
     * 打断正在进行的登录（2026-11-02 需求）：停在登录页，不报错。
     * 局域网连不上的地址会一直等到 10s 连接超时，用户不该被这个等待卡住。
     */
    fun cancelLogin() {
        loginJob?.cancel()
        loginJob = null
        _state.update { it.copy(loading = false, error = null) }
    }

    private fun readable(code: Int, msg: String): String = when (code) {
        -1 -> msg
        401, -2 -> "账号或密码错误"
        5000 -> "请求签名校验失败（协议可能已更新）"
        else -> msg
    }
}
