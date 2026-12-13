package fr.bgtube

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.util.concurrent.ConcurrentHashMap

data class Track(
    val url: String,
    val title: String,
    val artist: String,
    val durationSec: Long,
    val thumb: String?,
)

object Yt {
    private const val CACHE_MS = 4L * 60 * 60 * 1000 // les liens de flux YouTube expirent après ~6 h
    private val cache = ConcurrentHashMap<String, Pair<Long, MediaItem>>()

    private val urlRegex = Regex("""https?://\S+""")

    /** Extrait un lien YouTube d'un texte (recherche collée ou texte partagé). */
    fun findLink(text: String): String? =
        urlRegex.findAll(text).map { it.value }
            .firstOrNull { "youtube.com/" in it || "youtu.be/" in it }

    suspend fun search(query: String, music: Boolean): List<Track> = withContext(Dispatchers.IO) {
        val service = ServiceList.YouTube
        val filter = if (music) "music_songs" else "videos"
        val handler = service.searchQHFactory.fromQuery(query, listOf(filter), "")
        val info = SearchInfo.getInfo(service, handler)
        info.relatedItems
            .filterIsInstance<StreamInfoItem>()
            .map { item ->
                Track(
                    url = item.url,
                    title = item.name,
                    artist = item.uploaderName ?: "",
                    durationSec = item.duration,
                    thumb = item.thumbnails.maxByOrNull { it.height }?.url,
                )
            }
            .distinctBy { it.url }
    }

    fun invalidate(url: String) {
        cache.remove(normalize(url))
    }

    suspend fun suggest(query: String): List<String> = withContext(Dispatchers.IO) {
        ServiceList.YouTube.suggestionExtractor.suggestionList(query)
    }

    /** Transforme un lien YouTube / YouTube Music en élément lisible par le lecteur (flux audio seul). */
    suspend fun resolve(url: String): MediaItem = withContext(Dispatchers.IO) {
        val key = normalize(url)
        cache[key]?.let { (t, item) ->
            if (System.currentTimeMillis() - t < CACHE_MS) return@withContext item
        }

        val info = StreamInfo.getInfo(ServiceList.YouTube, key)

        val audio = info.audioStreams
            .filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
            .sortedWith(
                compareByDescending<AudioStream> {
                    it.audioTrackType == null || it.audioTrackType == AudioTrackType.ORIGINAL
                }.thenByDescending { it.averageBitrate }
            )
            .firstOrNull()

        var mime: String? = null
        val streamUrl = audio?.content
            ?: info.hlsUrl?.takeIf { it.isNotEmpty() }?.also { mime = MimeTypes.APPLICATION_M3U8 }
            ?: info.videoStreams.firstOrNull { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }?.content
            ?: throw IllegalStateException("Aucun flux audio trouvé pour cette vidéo")

        val thumb = info.thumbnails.maxByOrNull { it.height }?.url
        val item = MediaItem.Builder()
            .setMediaId(key)
            .setUri(streamUrl)
            .apply { mime?.let { setMimeType(it) } }
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(info.name)
                    .setArtist(info.uploaderName)
                    .setArtworkUri(thumb?.let(Uri::parse))
                    .build()
            )
            .build()

        cache[key] = System.currentTimeMillis() to item
        item
    }

    private fun normalize(url: String) =
        url.replace("music.youtube.com", "www.youtube.com").replace("m.youtube.com", "www.youtube.com")
}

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
