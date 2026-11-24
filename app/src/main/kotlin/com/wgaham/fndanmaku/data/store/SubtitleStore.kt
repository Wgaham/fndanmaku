package com.wgaham.fndanmaku.data.store

import kotlinx.serialization.json.Json
import java.io.File

/**
 * 字幕进度偏移的本地持久化（2026-11-02）。
 *
 * 按**单集**存（key = 飞牛 item guid），和弹幕校准同一个粒度：同一部片里各集的偏移
 * 经常不一样（不同压制组、不同片源），按季存会互相带偏。
 *
 * 只有一个 JSON 文件，够用了；写临时文件再 rename，避免半截文件。
 */
class SubtitleStore(filesDir: File) {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val file = File(File(filesDir, "subtitle"), "delays.json")

    private val lock = Any()

    /** 这一集的字幕偏移（秒），>0 = 字幕整体延后 */
    fun delay(itemGuid: String): Double = synchronized(lock) {
        read()[itemGuid] ?: 0.0
    }

    fun putDelay(itemGuid: String, sec: Double) = synchronized(lock) {
        val all = read().toMutableMap()
        if (sec == 0.0) all.remove(itemGuid) else all[itemGuid] = sec
        writeAtomic(json.encodeToString(all.toMap()))
    }

    private fun read(): Map<String, Double> {
        if (!file.exists()) return emptyMap()
        return runCatching { json.decodeFromString<Map<String, Double>>(file.readText()) }
            .getOrDefault(emptyMap())
    }

    private fun writeAtomic(text: String) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(file)) {
            file.writeText(text)
            tmp.delete()
        }
    }
}
