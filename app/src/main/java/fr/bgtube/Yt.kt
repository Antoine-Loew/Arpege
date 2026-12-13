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

/** En-têtes HTTP à envoyer selon le "client" YouTube qui a fourni le lien de flux (paramètre c=). */
object StreamHeaders {
    private const val VR_UA =
        "com.google.android.apps.youtube.vr.oculus/1.61.48 (Linux; U; Android 12; en_US; Oculus Quest 3; Build/SQ3A.220605.009.A1; Cronet/132.0.6808.3)"

    private val androidUa by lazy {
        helperUa("getAndroidUserAgent") ?: "com.google.android.youtube/20.10.38 (Linux; U; Android 15) gzip"
    }
    private val iosUa by lazy {
        helperUa("getIosUserAgent")
            ?: "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"
    }

    // Appel par réflexion pour rester compatible avec toutes les versions de NewPipeExtractor
    private fun helperUa(name: String): String? = runCatching {
        Class.forName("org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper")
            .getMethod(name, Localization::class.java)
            .invoke(null, *arrayOf<Any?>(null)) as String
    }.getOrNull()

    fun forUrl(url: String): Map<String, String> {
        val c = runCatching { Uri.parse(url).getQueryParameter("c") }.getOrNull()?.uppercase()
        return when {
            c == null -> mapOf("User-Agent" to OkDownloader.USER_AGENT)
            c.startsWith("ANDROID_VR") -> mapOf("User-Agent" to VR_UA)
            c.startsWith("ANDROID") -> mapOf("User-Agent" to androidUa)
            c.startsWith("IOS") -> mapOf("User-Agent" to iosUa)
            else -> mapOf(
                "User-Agent" to OkDownloader.USER_AGENT,
                "Origin" to "https://www.youtube.com",
                "Referer" to "https://www.youtube.com/",
            )
        }
    }
}
