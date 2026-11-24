package com.wgaham.fndanmaku.data.fnos

import java.security.MessageDigest
import kotlin.random.Random

/**
 * Authx 签名算法（docs/fnos-protocol.md §2.1–2.2）。
 * 单独抽出来是因为 mpv 直接拉 media/range，需要自己造一份请求头，签名逻辑不能有两份实现。
 */
object Authx {

    fun md5(input: String): String {
        val bytes = MessageDigest.getInstance("MD5").digest(input.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }

    fun nonce(): Int = Random.nextInt(900000) + 100000

    /**
     * 把 query 里的 `%XX` 还原成原字符（**不动 `+`**）。
     *
     * 服务端签的是**解码后**的 query：2026-11-05 实测 `GET /search/list?q=无职`，
     * 若用 `q=%E6%97%A0%E8%81%8C` 去算 sign 会直接 `code=5000 invalid sign`；
     * 用 `q=无职` 算才对。ASCII 关键字两种写法一样，所以以前没暴露过。
     */
    fun percentDecode(s: String): String {
        if (s.indexOf('%') < 0) return s
        val out = StringBuilder(s.length)
        val bytes = java.io.ByteArrayOutputStream()
        var i = 0
        fun flush() {
            if (bytes.size() > 0) {
                out.append(String(bytes.toByteArray(), Charsets.UTF_8))
                bytes.reset()
            }
        }
        while (i < s.length) {
            val c = s[i]
            if (c == '%' && i + 2 < s.length) {
                val hex = s.substring(i + 1, i + 3)
                val v = hex.toIntOrNull(16)
                if (v != null) {
                    bytes.write(v)
                    i += 3
                    continue
                }
            }
            flush()
            out.append(c)
            i++
        }
        flush()
        return out.toString()
    }

    /**
     * @param path  encodedPath，含 /v/api/v1 前缀，不含 query
     * @param query 原始 query 串（不排序、不重编码），无 query 传 null
     * @param body  最终发送的 body 原文，非 POST/PUT 传 null
     */
    fun headerValue(method: String, path: String, query: String?, body: String?): String {
        val bodyMd5 = when {
            method.equals("GET", true) || method.equals("HEAD", true) -> md5(query ?: "")
            else -> md5(body ?: "")
        }
        val nonce = nonce()
        val timestamp = System.currentTimeMillis()
        val sign = md5(
            "${FnosConstants.API_KEY}_${path}_${nonce}_${timestamp}_${bodyMd5}_${FnosConstants.API_SECRET}"
        )
        return "nonce=$nonce&timestamp=$timestamp&sign=$sign"
    }
}
