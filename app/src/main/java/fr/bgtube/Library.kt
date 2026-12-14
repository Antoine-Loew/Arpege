package fr.bgtube

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Tout ce qui est perso : historique d'écoute, titres likés, playlists, réglages.
 * Stocké en local dans un fichier JSON (rien ne part sur un serveur).
 */
object Library {
    const val LIKES = "likes"
    private const val MAX_HISTORY = 1000

    private var file: File? = null
    private val io = Executors.newSingleThreadExecutor()

    var playlists by mutableStateOf<List<Playlist>>(emptyList())
        private set
    var stats by mutableStateOf<Map<String, PlayStat>>(emptyMap())
        private set
    var autoplay by mutableStateOf(true)
        private set
    var dataSaver by mutableStateOf(true)
        private set

    val likes: Playlist
        get() = playlists.firstOrNull { it.id == LIKES } ?: Playlist(LIKES, "Titres likés", emptyList())

    fun init(ctx: Context) {
        file = File(ctx.filesDir, "library.json")
        runCatching { load() }
        if (playlists.none { it.id == LIKES }) {
            playlists = listOf(Playlist(LIKES, "Titres likés", emptyList())) + playlists
        }
    }

    // ---- Historique ----

    fun recordPlay(t: Track) {
        if (t.url.isBlank()) return
        val old = stats[t.url]
        val track = if (t.thumb == null && old != null) t.copy(thumb = old.track.thumb) else t
        var m = stats + (t.url to PlayStat(track, (old?.count ?: 0) + 1, System.currentTimeMillis()))
        if (m.size > MAX_HISTORY) {
            m = m.values.sortedByDescending { it.lastPlayed }.take(MAX_HISTORY).associateBy { it.track.url }
        }
        stats = m
        save()
    }

    fun recent(): List<PlayStat> = stats.values.sortedByDescending { it.lastPlayed }

    fun clearHistory() {
        stats = emptyMap()
        save()
    }

    // ---- Likes & playlists ----

    fun isLiked(url: String) = likes.tracks.any { it.url == url }

    fun toggleLike(t: Track) {
        playlists = playlists.map { p ->
            if (p.id != LIKES) p
            else if (p.tracks.any { it.url == t.url }) p.copy(tracks = p.tracks.filter { it.url != t.url })
            else p.copy(tracks = listOf(t) + p.tracks)
        }
        save()
    }

    fun createPlaylist(name: String): String {
        val id = UUID.randomUUID().toString()
        playlists = playlists + Playlist(id, name.ifBlank { "Ma playlist" }, emptyList())
        save()
        return id
    }

    fun addTo(playlistId: String, t: Track) {
        playlists = playlists.map { p ->
            if (p.id == playlistId && p.tracks.none { it.url == t.url }) p.copy(tracks = p.tracks + t) else p
        }
        save()
    }

    fun removeFrom(playlistId: String, url: String) {
        playlists = playlists.map { p ->
            if (p.id == playlistId) p.copy(tracks = p.tracks.filter { it.url != url }) else p
        }
        save()
    }

    fun deletePlaylist(id: String) {
        if (id == LIKES) return
        playlists = playlists.filter { it.id != id }
        save()
    }

    /** Ajoute des titres importés aux likes (sans doublons). Renvoie le nombre de nouveaux. */
    fun importLikes(tracks: List<Track>): Int {
        val current = likes.tracks
        val known = current.map { it.url }.toHashSet()
        val fresh = tracks.filter { known.add(it.url) }
        playlists = playlists.map { p -> if (p.id == LIKES) p.copy(tracks = current + fresh) else p }
        save()
        return fresh.size
    }

    /** Crée une playlist importée (nom unique). */
    fun importPlaylist(name: String, tracks: List<Track>) {
        val names = playlists.map { it.name }.toSet()
        var finalName = name.ifBlank { "Playlist importée" }
        var i = 2
        while (finalName in names) finalName = "$name ($i)".also { i++ }
        playlists = playlists + Playlist(UUID.randomUUID().toString(), finalName, tracks.distinctBy { it.url })
        save()
    }

    fun updateDataSaver(on: Boolean) {
        dataSaver = on
        save()
    }

    fun updateAutoplay(on: Boolean) {
        autoplay = on
        save()
    }

    // ---- Stockage ----

    private fun load() {
        val f = file ?: return
        if (!f.exists()) return
        val data = parse(f.readText())
        autoplay = data.autoplay
        dataSaver = data.dataSaver
        playlists = data.playlists
        stats = data.stats
    }

    private class Data(
        val autoplay: Boolean,
        val dataSaver: Boolean,
        val playlists: List<Playlist>,
        val stats: Map<String, PlayStat>,
    )

    private fun parse(text: String): Data {
        val o = JSONObject(text)
        val pls = o.optJSONArray("playlists") ?: JSONArray()
        val playlists = (0 until pls.length()).map { i ->
            val p = pls.getJSONObject(i)
            val ts = p.optJSONArray("tracks") ?: JSONArray()
            Playlist(
                p.getString("id"),
                p.getString("name"),
                (0 until ts.length()).map { j -> Track.fromJson(ts.getJSONObject(j)) },
            )
        }

        val st = o.optJSONArray("stats") ?: JSONArray()
        val stats = (0 until st.length()).map { i ->
            val s = st.getJSONObject(i)
            PlayStat(Track.fromJson(s.getJSONObject("track")), s.getInt("count"), s.getLong("last"))
        }.associateBy { it.track.url }
        return Data(o.optBoolean("autoplay", true), o.optBoolean("dataSaver", true), playlists, stats)
    }

    /** Tout le contenu perso au format JSON (sert aussi de fichier de sauvegarde). */
    fun exportJson(): String = toJson().put("app", "arpege").put("exportedAt", System.currentTimeMillis()).toString(2)

    /**
     * Restaure une sauvegarde en la FUSIONNANT avec l'existant (rien n'est perdu) :
     * likes et playlists complétés, pour les compteurs d'écoute on garde le plus grand.
     * Renvoie un petit résumé.
     */
    fun restoreJson(text: String): String {
        val d = parse(text)
        var added = 0
        val merged = playlists.toMutableList()
        for (p in d.playlists) {
            val i = merged.indexOfFirst { it.id == p.id }
            if (i < 0) {
                merged += p
                added += p.tracks.size
            } else {
                val known = merged[i].tracks.map { it.url }.toHashSet()
                val fresh = p.tracks.filter { known.add(it.url) }
                added += fresh.size
                merged[i] = merged[i].copy(tracks = merged[i].tracks + fresh)
            }
        }
        playlists = merged
        val s = stats.toMutableMap()
        for ((url, b) in d.stats) {
            val a = s[url]
            s[url] = if (a == null) b else PlayStat(a.track, maxOf(a.count, b.count), maxOf(a.lastPlayed, b.lastPlayed))
        }
        stats = s
        save()
        return "$added titres restaurés dans tes playlists, ${d.stats.size} entrées d'historique"
    }

    private fun toJson(): JSONObject {
        return JSONObject()
            .put("autoplay", autoplay)
            .put("dataSaver", dataSaver)
            .put("playlists", JSONArray().apply {
                playlists.forEach { p ->
                    put(
                        JSONObject()
                            .put("id", p.id)
                            .put("name", p.name)
                            .put("tracks", JSONArray().apply { p.tracks.forEach { put(it.toJson()) } })
                    )
                }
            })
            .put("stats", JSONArray().apply {
                stats.values.forEach { s ->
                    put(JSONObject().put("track", s.track.toJson()).put("count", s.count).put("last", s.lastPlayed))
                }
            })
    }

    private fun save() {
        val f = file ?: return
        val text = toJson().toString()
        io.execute {
            runCatching {
                val tmp = File(f.path + ".tmp")
                tmp.writeText(text)
                tmp.renameTo(f)
            }
        }
    }
}
