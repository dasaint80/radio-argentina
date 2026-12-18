package com.radioargentina.app

import org.json.JSONObject

/**
 * One station from the app's station list (stations.json). [codec] holds the band and frequency
 * ("FM 98.3"), and [clicks] the popularity rank (higher = more popular).
 */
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
        .put("id", id)
        .put("name", name)
        .put("url", url)
        .put("logo", favicon)
        .put("province", province)
        .put("band", codec)
        .put("hls", hls)
        .put("rank", clicks)

    companion object {
        /**
         * Reads a station from stations.json (id, name, url, logo, province, band, hls, rank).
         * Also accepts the Radio Browser format that version 0.1.x saved favourites in, so those
         * can be matched up with the new list.
         */
        fun fromJson(o: JSONObject): Station? {
            val id = o.optString("id").ifBlank { o.optString("stationuuid") }.trim()
            val name = o.optString("name").trim()
            val url = o.optString("url").trim().let { u ->
                // Old saved format: prefer the resolved stream address.
                o.optString("url_resolved").trim().ifBlank { u }
            }
            if (id.isEmpty() || name.isEmpty() || !url.startsWith("http")) return null
            val band = o.optString("band").ifBlank { o.optString("codec") }.trim()
                .let { if (it.equals("UNKNOWN", true)) "" else it }
            val hls = o.optBoolean("hls", false) || o.optInt("hls", 0) == 1 ||
                url.substringBefore('?').endsWith(".m3u8", true)
            return Station(
                id = id,
                name = name,
                url = url,
                favicon = o.optString("logo").ifBlank { o.optString("favicon") }.trim(),
                province = o.optString("province").ifBlank { o.optString("state") }.trim(),
                codec = band,
                bitrate = o.optInt("bitrate"),
                hls = hls,
                clicks = if (o.has("rank")) o.optInt("rank") else o.optInt("clickcount"),
                votes = 0,
                tags = o.optString("tags"),
            )
        }
    }
}
