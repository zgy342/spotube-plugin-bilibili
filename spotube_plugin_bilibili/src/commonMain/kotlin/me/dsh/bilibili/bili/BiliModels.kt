package me.dsh.bilibili.bili

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

internal val BiliJson = Json {
    ignoreUnknownKeys = true
    isLenient = true
    coerceInputValues = true
    explicitNulls = false
}

@Serializable
data class NavResponse(
    val code: Int = -1,
    val data: NavData? = null,
)

@Serializable
data class NavData(
    @SerialName("isLogin") val isLogin: Boolean = false,
    @SerialName("wbi_img") val wbiImg: WbiImg? = null,
)

@Serializable
data class WbiImg(
    @SerialName("img_url") val imgUrl: String = "",
    @SerialName("sub_url") val subUrl: String = "",
)

@Serializable
data class SearchResponse(
    val code: Int = -1,
    val message: String = "",
    val data: SearchData? = null,
)

@Serializable
data class SearchData(
    val result: List<SearchItem> = emptyList(),
)

@Serializable
data class SearchItem(
    val bvid: String? = null,
    val title: String? = null,
    val author: String? = null,
    /** "m:ss" or "h:mm:ss" */
    val duration: String? = null,
    val play: Long = 0,
    val pubdate: Long = 0,
    @SerialName("type_name") val typeName: String? = null,
)

@Serializable
data class ViewResponse(
    val code: Int = -1,
    val data: ViewData? = null,
)

@Serializable
data class ViewData(
    val bvid: String = "",
    val cid: Long = 0,
    val title: String = "",
    /** seconds */
    val duration: Int = 0,
    val owner: Owner? = null,
    val pages: List<PageInfo> = emptyList(),
)

@Serializable
data class Owner(val name: String = "")

@Serializable
data class PageInfo(
    val cid: Long = 0,
    val page: Int = 0,
    val part: String = "",
    val duration: Int = 0,
)

@Serializable
data class PlayUrlResponse(
    val code: Int = -1,
    val message: String = "",
    val data: PlayUrlData? = null,
)

@Serializable
data class PlayUrlData(
    val dash: DashData? = null,
    val durl: List<DurlItem> = emptyList(),
)

@Serializable
data class DashData(
    val audio: List<DashAudioItem> = emptyList(),
)

@Serializable
data class DashAudioItem(
    /** 30216 = 64k, 30232 = 132k, 30280 = 192k, 30250 = Dolby, 30251 = Hi-Res */
    val id: Int = 0,
    @SerialName("baseUrl") val baseUrl: String = "",
    @SerialName("base_url") val baseUrlAlt: String = "",
    @SerialName("backupUrl") val backupUrl: List<String> = emptyList(),
    @SerialName("backup_url") val backupUrlAlt: List<String> = emptyList(),
    val bandwidth: Long = 0,
    val codecs: String = "",
    @SerialName("mimeType") val mimeType: String = "",
) {
    fun allUrls(): List<String> = buildList {
        if (baseUrl.isNotBlank()) add(baseUrl)
        if (baseUrlAlt.isNotBlank()) add(baseUrlAlt)
        backupUrl.filter { it.isNotBlank() }.forEach { add(it) }
        backupUrlAlt.filter { it.isNotBlank() }.forEach { add(it) }
    }

    fun label(): String = when (id) {
        30216 -> "64k"
        30232 -> "132k"
        30280 -> "192k"
        30250 -> "Dolby"
        30251 -> "Hi-Res"
        else -> "${bandwidth / 1000}k"
    }
}

@Serializable
data class DurlItem(
    val url: String = "",
    val length: Long = 0,
    val order: Int = 0,
)
