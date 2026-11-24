package com.wgaham.fndanmaku

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

@Serializable data object HomeKey : NavKey

/** 「我的」：底部第二个 Tab（B6） */
@Serializable data object MineKey : NavKey

/** 设置中心（E1）：从「我的」进入，压栈而不是切 Tab */
@Serializable data object SettingsKey : NavKey

/** 全局搜索（2026-11-05）：首页右上角放大镜进入 */
@Serializable data object SearchKey : NavKey

@Serializable
data class LibraryKey(val guid: String, val title: String) : NavKey

/**
 * 详情页所需的元信息直接从列表条目带过来，避免为一个"详情"再要一个协议里没有的接口。
 */
@Serializable
data class DetailKey(
    val guid: String,
    val title: String,
    val poster: String = "",
    val overview: String = "",
    val score: Double = 0.0,
    /** 年份（条目 air_date 前四位），详情页大图下方显示 */
    val year: String = "",
    /** 详情页大图（服务端有就带上；没有时详情页回落到第一集剧照 / 竖版海报） */
    val backdrop: String = "",
) : NavKey
