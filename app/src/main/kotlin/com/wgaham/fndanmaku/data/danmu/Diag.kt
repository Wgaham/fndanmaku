package com.wgaham.fndanmaku.data.danmu

import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 极简诊断日志：追加到 `filesDir/diag-danmu.log`（超过 64 KB 清空重来）。
 *
 * **为什么不用 logcat**（2026-11-05 排查实录）：这台 HyperOS 机器上 `adb logcat -g` 显示
 * `8 MiB (2 MiB consumed, **8 KiB readable**)`——可读窗口只有约 50 行，而微信三个进程
 * 在狂刷 `AudioTrackImpl`（每秒上百行），业务日志写进去瞬间就被挤掉，
 * 连 `adb shell log -t X hi` 自己都捞不回来。写文件不受这个限制。
 *
 * 取日志：`adb shell run-as com.wgaham.fndanmaku.debug cat files/diag-danmu.log`
 */
internal object Diag {

    private const val MAX_BYTES = 64 * 1024L

    @Volatile
    private var file: File? = null

    private val ts = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    fun init(dir: File) {
        file = File(dir, "diag-danmu.log")
    }

    @Synchronized
    fun log(msg: String) {
        // 顺手也写给 logcat（能用的时候更方便）
        Log.i("DdpDiag", msg)
        val f = file ?: return
        runCatching {
            if (f.length() > MAX_BYTES) f.writeText("")
            f.appendText("${ts.format(Date())} $msg\n")
        }
    }
}
