package fr.bgtube

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.linkhandler.SearchQueryHandler
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.io.File
import java.io.IOException
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

object Yt {
    private const val CACHE_MS = 4L * 60 * 60 * 1000 // les liens de flux YouTube expirent après ~6 h

    private class Entry(
        val time: Long,
        val stream: String,
        val track: Track,
        val related: List<Track>,
        val tags: List<String>,
    )

    private val cache = ConcurrentHashMap<String, Entry>()
    private val urlRegex = Regex("""https?://\S+""")
    private val idRegex = Regex("""(?:v=|youtu\.be/|shorts/|/embed/|/live/)([A-Za-z0-9_-]{11})""")

    /** Extrait un lien YouTube d'un texte (recherche collée ou texte partagé). */
    fun findLink(text: String): String? =
        urlRegex.findAll(text).map { it.value }
            .firstOrNull { "youtube.com/" in it || "youtu.be/" in it }

    /** Identifiant unique d'un titre : youtube.com et music.youtube.com donnent la même clé. */
    fun key(url: String): String =
        idRegex.find(url)?.groupValues?.get(1)?.let { "https://www.youtube.com/watch?v=$it" } ?: url

    private fun cleanArtist(a: String?) = (a ?: "").removeSuffix(" - Topic").trim()

    private fun StreamInfoItem.toTrack() = Track(
        url = key(url),
        title = name,
        artist = cleanArtist(uploaderName),
        durationSec = duration,
        thumb = thumbnails.maxByOrNull { it.height }?.url,
    )

    fun fromItem(item: StreamInfoItem): Track = item.toTrack()

    /** Une recherche en cours : permet de charger la page suivante quand on arrive en bas. */
    class SearchSession(val handler: SearchQueryHandler, @Volatile var nextPage: Page?) {
        val hasMore get() = Page.isValid(nextPage)
    }

    suspend fun search(query: String, music: Boolean): Pair<List<Track>, SearchSession> = withContext(Dispatchers.IO) {
        val service = ServiceList.YouTube
        val filter = if (music) "music_songs" else "videos"
        val handler = service.searchQHFactory.fromQuery(query, listOf(filter), "")
        val info = SearchInfo.getInfo(service, handler)
        val tracks = info.relatedItems
            .filterIsInstance<StreamInfoItem>()
            .map { it.toTrack() }
            .distinctBy { it.url }
        tracks to SearchSession(handler, info.nextPage)
    }

    suspend fun searchMore(session: SearchSession): List<Track> = withContext(Dispatchers.IO) {
        val page = session.nextPage
        if (!Page.isValid(page)) return@withContext emptyList()
        val more = SearchInfo.getMoreItems(ServiceList.YouTube, session.handler, page)
        session.nextPage = more.nextPage
        more.items.filterIsInstance<StreamInfoItem>().map { it.toTrack() }
    }

    // ---- Format audio retenu pour chaque titre ----
    // Le cache audio range un titre sous son nom : il ne faut JAMAIS mélanger deux formats (Opus en Wi-Fi,
    // AAC en 4G…) dans le même fichier, sinon le son est corrompu (erreurs de décodage / de lecture).
    // On mémorise donc le format choisi la 1re fois et on le garde, quel que soit le réseau ensuite.
    private val formats by lazy { App.ctx.getSharedPreferences("formats", android.content.Context.MODE_PRIVATE) }
    private val refused = ConcurrentHashMap<String, MutableSet<Int>>()

    private fun idOf(k: String) = idRegex.find(k)?.groupValues?.get(1) ?: k

    /** YouTube a refusé ce format (403) : on en essaiera un autre. Renvoie false si déjà noté. */
    fun refuseFormat(url: String, itag: Int): Boolean {
        val k = key(url)
        val added = refused.getOrPut(k) { java.util.Collections.synchronizedSet(HashSet()) }.add(itag)
        if (added) {
            formats.edit().remove(idOf(k)).apply()
            AudioCache.removeTrack(k) // le début déjà en cache est dans l'ancien format
            invalidate(url)
        }
        return added
    }

    suspend fun suggest(query: String): List<String> = withContext(Dispatchers.IO) {
        ServiceList.YouTube.suggestionExtractor.suggestionList(query)
    }

    /** Bloquant (réseau) : jamais sur le thread principal. */
    private fun load(url: String): Entry {
        val k = key(url)
        cache[k]?.let { if (System.currentTimeMillis() - it.time < CACHE_MS) return it }

        val info = StreamInfo.getInfo(ServiceList.YouTube, k)
        val streams = info.audioStreams
            .filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
        val refusedHere = refused[k].orEmpty()
        val original = streams.filter { it.audioTrackType == null || it.audioTrackType == AudioTrackType.ORIGINAL }
            .ifEmpty { streams }
            .filter { it.itag !in refusedHere }
        if (original.isEmpty()) {
            throw FatalPlaybackIOException(
                if (refusedHere.isEmpty()) "Aucun flux audio pour cette vidéo" else "YouTube refuse tous les formats de ce titre"
            )
        }
        // Déjà commencé / en cache dans un format ? On garde celui-là (sinon cache corrompu).
        val remembered = formats.getInt(idOf(k), -1)
        // Sinon : en Wi-Fi la meilleure qualité, en 4G/5G selon le réglage (éco ~70, normale ~128, max ~160 kb/s).
        val best = original.maxByOrNull { it.averageBitrate }
        val audio = original.firstOrNull { it.itag == remembered } ?: (if (Net.isMetered()) {
            when (Library.mobileQuality) {
                0 -> original.minByOrNull { kotlin.math.abs(it.averageBitrate - 70) }
                1 -> original.filter { it.averageBitrate in 1..135 }.maxByOrNull { it.averageBitrate } ?: best
                else -> best
            }
        } else best) ?: throw FatalPlaybackIOException("Aucun flux audio pour cette vidéo")
        if (audio.itag != remembered) {
            if (remembered != -1) AudioCache.removeTrack(k) // ancien format plus proposé : on repart de zéro
            formats.edit().putInt(idOf(k), audio.itag).apply()
        }

        val entry = Entry(
            time = System.currentTimeMillis(),
            stream = audio.content,
            track = Track(k, info.name, cleanArtist(info.uploaderName), info.duration,
                info.thumbnails.maxByOrNull { it.height }?.url),
            related = info.relatedItems.filterIsInstance<StreamInfoItem>()
                .map { it.toTrack() }
                .filter { it.url != k },
            tags = runCatching { info.tags.orEmpty() }.getOrDefault(emptyList()),
        )
        cache[k] = entry
        relatedMem[k] = entry.related to entry.tags
        saveRelated(k, entry.related, entry.tags)
        return entry
    }

    // ---- Cache disque des titres similaires (3 jours) : les recos ne retéléchargent pas tout ----

    private const val RELATED_TTL_MS = 3L * 24 * 60 * 60 * 1000
    private val relatedMem = ConcurrentHashMap<String, Pair<List<Track>, List<String>>>()

    private fun relatedFile(k: String): File {
        val id = idRegex.find(k)?.groupValues?.get(1) ?: Integer.toHexString(k.hashCode())
        return File(App.ctx.cacheDir, "related/$id.json")
    }

    private fun saveRelated(k: String, related: List<Track>, tags: List<String>) = runCatching {
        val f = relatedFile(k)
        f.parentFile?.mkdirs()
        f.writeText(
            JSONObject()
                .put("time", System.currentTimeMillis())
                .put("tags", JSONArray(tags))
                .put("related", JSONArray().apply { related.forEach { put(it.toJson()) } })
                .toString()
        )
    }

    private fun loadRelatedFromDisk(k: String): Pair<List<Track>, List<String>>? = runCatching {
        val f = relatedFile(k)
        if (!f.exists()) return null
        val o = JSONObject(f.readText())
        if (System.currentTimeMillis() - o.getLong("time") > RELATED_TTL_MS) return null
        val rel = o.getJSONArray("related")
        val tags = o.getJSONArray("tags")
        (0 until rel.length()).map { Track.fromJson(rel.getJSONObject(it)) } to
            (0 until tags.length()).map { tags.getString(it) }
    }.getOrNull()

    private fun relatedInfo(url: String): Pair<List<Track>, List<String>> {
        val k = key(url)
        relatedMem[k]?.let { return it }
        loadRelatedFromDisk(k)?.let { relatedMem[k] = it; return it }
        val e = load(url)
        return e.related to e.tags
    }

    fun streamUrlBlocking(url: String): String = load(url).stream

    suspend fun track(url: String): Track = withContext(Dispatchers.IO) { load(url).track }

    /** Titres similaires proposés par YouTube pour ce morceau. */
    suspend fun related(url: String): List<Track> = withContext(Dispatchers.IO) { relatedInfo(url).first }

    /** Tags YouTube du morceau (servent à deviner le style musical). */
    suspend fun tags(url: String): List<String> = withContext(Dispatchers.IO) { relatedInfo(url).second }

    fun invalidate(url: String) {
        cache.remove(key(url))
    }

    /**
     * Élément de lecture « paresseux » : le vrai lien audio n'est récupéré qu'au moment de jouer
     * (cf. PlaybackService). Les playlists démarrent donc tout de suite et les liens n'expirent jamais.
     */
    fun mediaItem(t: Track): MediaItem = MediaItem.Builder()
        .setMediaId(t.url)
        .setUri(Uri.parse("bgtube://play?u=" + Uri.encode(t.url)))
        .setCustomCacheKey(t.url) // clé de cache audio = le titre, stable
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(t.title)
                .setArtist(t.artist)
                .setArtworkUri(t.thumb?.let(Uri::parse))
                .setExtras(Bundle().apply { putLong("dur", t.durationSec) })
                .build()
        )
        .build()
}

fun MediaItem.toTrack(): Track = Track(
    url = mediaId,
    title = mediaMetadata.title?.toString() ?: "",
    artist = mediaMetadata.artist?.toString() ?: "",
    durationSec = mediaMetadata.extras?.getLong("dur") ?: 0L,
    thumb = mediaMetadata.artworkUri?.toString(),
)

/**
 * Adapte les requêtes vers les serveurs vidéo de YouTube (/videoplayback) comme le fait NewPipe :
 * méthode POST avec un petit corps, paramètre rn, User-Agent du client qui a fourni le lien.
 * Sans ça, YouTube répond 403 et rien ne joue.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
object YtRequest {
    private val POST_BODY = byteArrayOf(0x78, 0)
    private val requestNumber = java.util.concurrent.atomic.AtomicLong(0)

    private val visionOsUa by lazy {
        helperUa("getVisionOsUserAgent")
            ?: "com.google.visionos.youtube/1.04(RealityDevice17,1; U; CPU visionOS 26_6_0 like Mac OS X; FR)"
    }

    // Appel par réflexion pour rester compatible avec toutes les versions de NewPipeExtractor
    private fun helperUa(name: String): String? = runCatching {
        Class.forName("org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper")
            .getMethod(name, Localization::class.java)
            .invoke(null, *arrayOf<Any?>(Localization("fr", "FR"))) as String
    }.getOrNull()

    fun adapt(spec: androidx.media3.datasource.DataSpec): androidx.media3.datasource.DataSpec {
        val uri = spec.uri
        if (uri.path?.startsWith("/videoplayback") != true) return spec

        var url = uri.toString()
        if (!url.contains("&rn=")) url += "&rn=" + requestNumber.getAndIncrement()

        val headers = HashMap(spec.httpRequestHeaders)
        headers["TE"] = "trailers"
        headers["User-Agent"] = if (url.contains("&c=VISIONOS")) visionOsUa else OkDownloader.USER_AGENT
        if (url.contains("&c=WEB")) {
            headers["Origin"] = "https://www.youtube.com"
            headers["Referer"] = "https://www.youtube.com"
            headers["Sec-Fetch-Dest"] = "empty"
            headers["Sec-Fetch-Mode"] = "cors"
            headers["Sec-Fetch-Site"] = "cross-site"
        }

        return spec.buildUpon()
            .setUri(Uri.parse(url))
            .setHttpMethod(androidx.media3.datasource.DataSpec.HTTP_METHOD_POST)
            .setHttpBody(POST_BODY)
            .setHttpRequestHeaders(headers)
            .build()
    }
}
