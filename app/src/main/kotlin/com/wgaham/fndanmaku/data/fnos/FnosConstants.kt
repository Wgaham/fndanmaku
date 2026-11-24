package com.wgaham.fndanmaku.data.fnos

/**
 * 协议常量。官方前端硬编码值，可能随官方更新失效，失效时只改这里。
 * 来源：docs/fnos-protocol.md §2.3 / §2.4
 */
object FnosConstants {
    const val API_KEY = "NDzZTVxnRKP8Z0jXg1VAMonaG8akvh"
    const val API_SECRET = "16CCEB3D-AB42-077D-36A1-F355324E4237"

    /** 官方说法与社区一致，仍以自己的 NAS 实际配置为准 */
    const val DEFAULT_PORT = 5666

    const val CLIENT_NAME = "trimemedia-web"
    const val HEADER_AUTHX = "Authx"
    const val HEADER_AUTHORIZATION = "Authorization"
    const val HEADER_COOKIE = "Cookie"
    const val HEADER_TRIM_CLIENT = "x-trim-client"
    const val HEADER_TRIM_CLIENT_VERSION = "x-trim-client-version"
    const val COOKIE_VALUE = "mode=relay"
    const val TRIM_CLIENT_VALUE = "web"
    const val TRIM_CLIENT_VERSION_VALUE = "608"

    /** 无字幕轨时 play/info 返回的占位值 */
    const val NO_SUBTITLE = "_no_display_"
}

/**
 * 当前会话的 token。AuthxInterceptor 每个请求现取，切换服务器/重登后由 FnosRepo 写入。
 */
object ApiSession {
    @Volatile
    var token: String? = null

    /** 当前服务器地址（不含 /v），图片地址拼接要用 */
    @Volatile
    var baseUrl: String? = null
}
