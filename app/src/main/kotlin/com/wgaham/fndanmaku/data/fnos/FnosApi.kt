package com.wgaham.fndanmaku.data.fnos

import okhttp3.ResponseBody
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query

/**
 * baseUrl 形如 `{scheme}://{host}:{port}/v/`，所以这里的路径都从 `api/v1/` 开始。
 * 见 docs/fnos-protocol.md §1
 */
interface FnosApi {

    @POST("api/v1/login")
    suspend fun login(@Body body: LoginReq): Envelope<LoginData>

    @GET("api/v1/mediadb/list")
    suspend fun libraries(): Envelope<List<MediaLibrary>>

    @POST("api/v1/item/list")
    suspend fun items(@Body body: ItemListReq): Envelope<ItemListData>

    /** 条目详情：详情页大图（backdrops）只在这里有，2026-11-03 实测 */
    @GET("api/v1/item/{guid}")
    suspend fun itemDetail(@Path("guid") guid: String): Envelope<ItemDetail>

    @GET("api/v1/season/list/{guid}")
    suspend fun seasons(@Path("guid") guid: String): Envelope<List<Season>>

    @GET("api/v1/episode/list/{guid}")
    suspend fun episodes(@Path("guid") guid: String): Envelope<List<PlayListItem>>

    /** 全局搜索：`q` 是唯一参数（2026-11-05 实测；再加 page_size 会 invalid sign） */
    @GET("api/v1/search/list")
    suspend fun search(@Query("q") keyword: String): Envelope<List<PlayListItem>>

    @GET("api/v1/play/list")
    suspend fun playList(): Envelope<List<PlayListItem>>

    @POST("api/v1/logout")
    suspend fun logout(): Envelope<Unit>

    @POST("api/v1/play/info")
    suspend fun playInfo(@Body body: PlayInfoReq): Envelope<PlayInfo>

    @POST("api/v1/stream")
    suspend fun stream(@Body body: StreamReq): Envelope<StreamInfo>

    /**
     * 外挂字幕文件原样下载（`stream.subtitle_streams[]` 里 `is_external == 1` 的 guid）。
     * 返回值不是 JSON 信封，而是字幕文件字节；2026-11-02 实测：ASS/UTF-8 BOM、约 75KB。
     */
    @GET("api/v1/subtitle/dl/{guid}")
    suspend fun subtitleFile(@Path("guid") guid: String): ResponseBody

    /** 必须带 Referer（docs/fnos-protocol.md §2.4） */
    @POST("api/v1/play/record")
    suspend fun record(@Header("Referer") referer: String, @Body body: RecordReq): Envelope<Unit>
}
