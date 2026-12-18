package com.radioargentina.app

import org.json.JSONObject

/** One station from the Radio Browser directory (https://www.radio-browser.info). */
data class Station(
    val id: String,
    val name: String,
    val url: String,
    val favicon: String,
    val province: String,
    val codec: String,
    val bitrate: Int,
    val hls: Boolean,
    val clicks: Int,
    val votes: Int,
    val tags: String,
) {
    val subtitle: String
        get() = listOf(
            province,
            when {
                codec.isBlank() -> ""
                bitrate > 0 -> "$codec $bitrate kbps"
                else -> codec
            },
        ).filter { it.isNotBlank() }.joinToString(" · ")

    fun toJson(): JSONObject = JSONObject()
        .put("stationuuid", id)
        .put("name", name)
        .put("url_resolved", url)
        .put("favicon", favicon)
        .put("state", province)
        .put("codec", codec)
        .put("bitrate", bitrate)
        .put("hls", if (hls) 1 else 0)
        .put("clickcount", clicks)
        .put("votes", votes)
        .put("tags", tags)

    companion object {
        fun fromJson(o: JSONObject): Station? {
            val id = o.optString("stationuuid").trim()
            val name = o.optString("name").trim()
            val url = o.optString("url_resolved").trim().ifBlank { o.optString("url").trim() }
            if (id.isEmpty() || name.isEmpty() || !url.startsWith("http")) return null
            val codec = o.optString("codec").trim().let { if (it.equals("UNKNOWN", true)) "" else it }
            return Station(
                id = id,
                name = name,
                url = url,
                favicon = o.optString("favicon").trim(),
                province = o.optString("state").trim(),
                codec = codec,
                bitrate = o.optInt("bitrate"),
                hls = o.optInt("hls") == 1 || url.substringBefore('?').endsWith(".m3u8", true),
                clicks = o.optInt("clickcount"),
                votes = o.optInt("votes"),
                tags = o.optString("tags"),
            )
        }
    }
}
