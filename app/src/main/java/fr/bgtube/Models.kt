package fr.bgtube

import org.json.JSONObject

data class Track(
    val url: String,
    val title: String,
    val artist: String,
    val durationSec: Long,
    val thumb: String?,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("url", url)
        .put("title", title)
        .put("artist", artist)
        .put("dur", durationSec)
        .put("thumb", thumb ?: "")

    companion object {
        fun fromJson(o: JSONObject) = Track(
            url = o.getString("url"),
            title = o.optString("title"),
            artist = o.optString("artist"),
            durationSec = o.optLong("dur"),
            thumb = o.optString("thumb").ifEmpty { null },
        )
    }
}

data class Playlist(val id: String, val name: String, val tracks: List<Track>)

/** Statistiques d'écoute d'un titre (sert à l'historique et aux recos). */
data class PlayStat(val track: Track, val count: Int, val lastPlayed: Long)
