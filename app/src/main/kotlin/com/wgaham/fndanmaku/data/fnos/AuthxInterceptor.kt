package com.wgaham.fndanmaku.data.fnos

import okhttp3.Interceptor
import okhttp3.Response
import okio.Buffer

/**
 * 全项目唯一注入 Authx 与公共头的地方（docs/fnos-protocol.md §2）。
 * 任何业务代码都不许手拼 Authx —— 播放器要的那份头也走 [Authx.headerValue]。
 */
class AuthxInterceptor : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()

        // body 在 Authx 之后不会再被改写，此时读到即为最终原文
        val bodyText = if (request.method == "GET" || request.method == "HEAD") {
            null
        } else {
            request.body?.let { b -> Buffer().also { b.writeTo(it) }.readUtf8() }
        }

        // GET 的 query 不能是 %XX 形式：服务端按解码后的原文算 sign（中文关键字会 invalid sign）
        val queryForSign = request.url.encodedQuery?.let { Authx.percentDecode(it) }

        val builder = request.newBuilder()
            .header(
                FnosConstants.HEADER_AUTHX,
                Authx.headerValue(request.method, request.url.encodedPath, queryForSign, bodyText),
            )
            .header(FnosConstants.HEADER_COOKIE, FnosConstants.COOKIE_VALUE)
            .header(FnosConstants.HEADER_TRIM_CLIENT, FnosConstants.TRIM_CLIENT_VALUE)
            .header(FnosConstants.HEADER_TRIM_CLIENT_VERSION, FnosConstants.TRIM_CLIENT_VERSION_VALUE)

        ApiSession.token?.takeIf { it.isNotBlank() }?.let {
            // 不带 Bearer 前缀
            builder.header(FnosConstants.HEADER_AUTHORIZATION, it)
        }

        return chain.proceed(builder.build())
    }
}
