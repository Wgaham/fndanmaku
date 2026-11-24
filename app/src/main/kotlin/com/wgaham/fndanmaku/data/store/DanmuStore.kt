package com.wgaham.fndanmaku.data.store

import com.wgaham.fndanmaku.data.danmu.DanmuCache
import com.wgaham.fndanmaku.data.danmu.DanmuMapping
import com.wgaham.fndanmaku.data.danmu.SeasonBinding
import kotlinx.serialization.json.Json
import java.io.File

/**
 * 弹幕的本地持久化：单集映射 + 季绑定 + 时间轴校准 + 弹幕缓存（DEVELOPMENT.md §6.5）。
 * 不用 Room：三个小 JSON 表 + 每集一个缓存文件就够；写临时文件再 rename，避免半截文件。
 */
class DanmuStore(filesDir: File) {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val dir = File(filesDir, "danmu")
    private val cacheDir = File(dir, "cache")
    private val mappingFile = File(dir, "mapping.json")
    /**
     * 弹幕时间轴校准（秒，D6）。key = **单集 guid（itemGuid）**，不跨集复用——
     * 每集片头误差并不一致，用户调过哪集就只作用于哪集（DEVELOPMENT.md §6.5）。
     * ⚠️ 早先注释写的「按番剧+季存」是过时描述，别照着它改成季级 key。
     */
    private val shiftsFile = File(dir, "shifts.json")
    /** 按「番剧+季」存的季级手动绑定（手动匹配后切集自动套用） */
    private val bindingsFile = File(dir, "season_bindings.json")

    private val lock = Any()

    // ---- 内存镜像（2026-11-09）----
    // 三张表都很小（实测 mapping.json 29 条 / 7 KB），但旧实现每次访问都是"整文件读 + 全量解析"，
    // 而调用点大多在 UI 协程里（PlayerViewModel.loadDanmu）→ 换集/重进播放页白付一次解析开销。
    // 现在首次访问读一次文件，之后全部内存命中；写入照旧**写穿**到文件（原子写保证一致性），
    // 进程重启后数据不丢。单进程自用，不做外部改动检测（谁也不会去手改这两个文件）。
    private var mappingMem: MutableMap<String, DanmuMapping>? = null
    private var shiftMem: MutableMap<String, Double>? = null
    private var bindingMem: MutableMap<String, SeasonBinding>? = null

    fun mapping(fnosKey: String): DanmuMapping? = synchronized(lock) {
        mappings()[fnosKey]
    }

    fun putMapping(fnosKey: String, entry: DanmuMapping) = synchronized(lock) {
        val all = mappings()
        all[fnosKey] = entry
        writeAtomic(mappingFile, json.encodeToString(all.toMap()))
    }

    fun cache(episodeId: Int): DanmuCache? = synchronized(lock) {
        val f = File(cacheDir, "$episodeId.json")
        if (!f.exists()) return null
        runCatching { json.decodeFromString<DanmuCache>(f.readText()) }.getOrNull()
    }

    fun putCache(cache: DanmuCache) = synchronized(lock) {
        if (!cacheDir.exists()) cacheDir.mkdirs()
        writeAtomic(File(cacheDir, "${cache.episodeId}.json"), json.encodeToString(cache))
    }

    /**
     * 清理太久没动过的弹幕缓存文件（2026-11-09）。
     *
     * `cache/{episodeId}.json` 单集约 200 KB（实测 13 集 3.3 MB）。旧实现只在**读取**时用 24h TTL
     * 拦住重新请求，文件本身从不回收——而且它在 filesDir（不是 cacheDir），系统不会帮清。
     * 这里按文件修改时间删掉 [maxAgeMs] 之前的：14 天是用户定的时限，足够长（重看的番不会白拉一次），
     * 又不至于无界增长。只清缓存（可再生），不动 mapping / season_bindings / shifts。
     *
     * 用修改时间而不是解析 JSON 里的 `fetchedAt`：删文件不需要语义，省掉 200 KB 的反序列化。
     *
     * @return 删掉的文件数
     */
    fun cleanExpiredCache(maxAgeMs: Long = CACHE_MAX_AGE_MS): Int = synchronized(lock) {
        var removed = 0
        val deadline = System.currentTimeMillis() - maxAgeMs
        cacheDir.listFiles()?.forEach { f ->
            if (f.isFile && f.lastModified() < deadline && runCatching { f.delete() }.getOrDefault(false)) {
                removed++
            }
        }
        removed
    }

    /**
     * 三张手工数据表的当前总大小（字节），给设置页「清理弹幕映射」右侧显示（2026-11-09）。
     * 只 stat 文件、不解析，所以随便调。
     */
    fun mappingDataSize(): Long = synchronized(lock) {
        listOf(mappingFile, bindingsFile, shiftsFile).sumOf { if (it.exists()) it.length() else 0L }
    }

    /**
     * 清空三张手工数据表（2026-11-09，设置页「清理弹幕映射」）：单集映射 + 季绑定 + 时间轴校准。
     *
     * 和 [cleanExpiredCache] 的区别：那些是"可再生"的缓存，这些是用户的匹配成果，删了要重新搜。
     *
     * ⚠️ 文件删完**必须把内存镜像也置空**——内存镜像是懒加载一次之后就不再读盘的，
     * 只删文件的话 `resolve()` 还会继续从内存里拿到旧映射，表现成"清了没用"，直到进程重启。
     *
     * @return 释放的字节数（给 Toast 用）
     */
    fun clearMappingData(): Long = synchronized(lock) {
        var freed = 0L
        for (f in listOf(mappingFile, bindingsFile, shiftsFile)) {
            if (!f.exists()) continue
            val len = f.length()
            if (runCatching { f.delete() }.getOrDefault(false)) freed += len
        }
        mappingMem = null
        bindingMem = null
        shiftMem = null
        freed
    }

    /** 手动校准值（D6）：按单集 guid，0 表示不偏移 */
    fun shiftOverride(seasonKey: String): Double = synchronized(lock) {
        shifts()[seasonKey] ?: 0.0
    }

    fun putShiftOverride(seasonKey: String, sec: Double) = synchronized(lock) {
        val all = shifts()
        if (sec == 0.0) all.remove(seasonKey) else all[seasonKey] = sec
        writeAtomic(shiftsFile, json.encodeToString(all.toMap()))
    }

    fun seasonBinding(seasonKey: String): SeasonBinding? = synchronized(lock) {
        bindings()[seasonKey]
    }

    fun putSeasonBinding(seasonKey: String, binding: SeasonBinding) = synchronized(lock) {
        val all = bindings()
        all[seasonKey] = binding
        writeAtomic(bindingsFile, json.encodeToString(all.toMap()))
    }

    // 三张表的内存镜像：懒加载，返回的 Map 就是缓存本体（调用方在 lock 内改它，再写穿到文件）
    private fun mappings(): MutableMap<String, DanmuMapping> =
        mappingMem ?: readMapping().toMutableMap().also { mappingMem = it }

    private fun shifts(): MutableMap<String, Double> =
        shiftMem ?: readShifts().toMutableMap().also { shiftMem = it }

    private fun bindings(): MutableMap<String, SeasonBinding> =
        bindingMem ?: readBindings().toMutableMap().also { bindingMem = it }

    private fun readBindings(): Map<String, SeasonBinding> {
        if (!bindingsFile.exists()) return emptyMap()
        return runCatching { json.decodeFromString<Map<String, SeasonBinding>>(bindingsFile.readText()) }
            .getOrDefault(emptyMap())
    }

    private fun readShifts(): Map<String, Double> {
        if (!shiftsFile.exists()) return emptyMap()
        return runCatching { json.decodeFromString<Map<String, Double>>(shiftsFile.readText()) }
            .getOrDefault(emptyMap())
    }

    private fun readMapping(): Map<String, DanmuMapping> {
        if (!mappingFile.exists()) return emptyMap()
        return runCatching {
            json.decodeFromString<Map<String, DanmuMapping>>(mappingFile.readText())
        }.getOrDefault(emptyMap())
    }

    private fun writeAtomic(target: File, text: String) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(target)) {
            target.writeText(text)
            tmp.delete()
        }
    }

    companion object {
        /**
         * 弹幕缓存文件的自动清理时限：**14 天**（2026-11-09 用户定）。
         * 注意别和读取侧的 24h TTL 搞混——那个决定"多久之后重新请求服务端"（防 `/comment` 限流），
         * 这个决定"多久没用的文件可以删掉"。14 天的量级下重看的番基本不会白拉。
         */
        private const val CACHE_MAX_AGE_MS = 14L * 24 * 60 * 60 * 1000
    }
}
