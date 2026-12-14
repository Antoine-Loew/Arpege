package fr.bgtube

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.io.BufferedInputStream
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipInputStream

/**
 * Import des likes / playlists YouTube Music.
 *
 * Les likes sont privés : sans se connecter à ton compte, le seul moyen propre est l'export officiel
 * Google Takeout (un .zip avec un CSV par playlist, likes compris). On lit le .zip (ou un .csv seul),
 * on récupère les identifiants des vidéos, puis le titre / l'artiste / la pochette de chacune.
 */
object Importer {

    class Parsed(val name: String, val ids: List<String>, val isLikes: Boolean, val fromZip: Boolean)

    private val idRegex = Regex("^[A-Za-z0-9_-]{11}$")
    private val likesName = Regex("""lik|j.?aime|aimé|gefällt|me gusta|mi piace""", RegexOption.IGNORE_CASE)

    /** Lit un .zip Takeout ou un .csv. Bloquant : à appeler hors du thread principal. */
    fun read(ctx: Context, uri: Uri): List<Parsed> {
        val displayName = ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: "Import"

        val input = BufferedInputStream(
            ctx.contentResolver.openInputStream(uri) ?: throw IllegalStateException("Fichier illisible")
        )
        input.use { stream ->
            stream.mark(4)
            val isZip = stream.read() == 'P'.code && stream.read() == 'K'.code
            stream.reset()

            if (!isZip) {
                val ids = parseCsv(readLimited(stream).toString(Charsets.UTF_8))
                return if (ids.isEmpty()) emptyList()
                else listOf(Parsed(cleanName(displayName), ids, isLikes = true, fromZip = false))
            }

            val out = ArrayList<Parsed>()
            ZipInputStream(stream).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val path = entry.name
                    if (entry.isDirectory || !path.endsWith(".csv", ignoreCase = true)) continue
                    // Les playlists (likes compris) sont dans un dossier "playlists" du Takeout
                    if (!path.contains("playlist", ignoreCase = true)) continue
                    val base = path.substringAfterLast('/')
                    val ids = parseCsv(readLimited(zip).toString(Charsets.UTF_8))
                    if (ids.isNotEmpty()) {
                        out += Parsed(cleanName(base), ids, likesName.containsMatchIn(base), fromZip = true)
                    }
                }
            }
            return out
        }
    }

    private const val MAX_CSV_BYTES = 20 * 1024 * 1024

    /** Lit au plus 20 Mo (un CSV de playlist fait quelques Ko : protège contre un fichier piégé). */
    fun readLimited(input: java.io.InputStream, max: Int = MAX_CSV_BYTES): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            if (out.size() > max) throw IllegalStateException("fichier trop gros")
        }
        return out.toByteArray()
    }

    /** Récupère les IDs vidéo d'un CSV Takeout (colonne 1 = ID, colonne 2 = date d'ajout). */
    fun parseCsv(text: String): List<String> {
        val rows = text.removePrefix("﻿").lineSequence().mapNotNull { line ->
            val fields = line.split(',').map { it.trim().trim('"') }
            val id = fields.firstOrNull { idRegex.matches(it) } ?: return@mapNotNull null
            id to fields.firstOrNull { it.length >= 10 && it[4] == '-' && it[7] == '-' }
        }.toList()
        // les plus récents d'abord, comme dans l'app YouTube Music
        return rows.sortedByDescending { it.second ?: "" }.map { it.first }.distinct()
    }

    private fun cleanName(file: String) = file
        .substringAfterLast('/')
        .removeSuffix(".csv").removeSuffix(".CSV").removeSuffix(".zip")
        .replace(Regex("""-(videos|vidéos|vídeos)$""", RegexOption.IGNORE_CASE), "")
        .trim()
        .ifEmpty { "Playlist importée" }

    /**
     * Titre, artiste et pochette de chaque vidéo (via l'oEmbed public de YouTube, léger et rapide).
     * Les vidéos supprimées / privées sont ignorées. [progress] avance d'un par vidéo traitée.
     */
    suspend fun resolve(ids: List<String>, progress: AtomicInteger): List<Track> = coroutineScope {
        val sem = Semaphore(8)
        ids.map { id ->
            async(Dispatchers.IO) {
                sem.withPermit {
                    try {
                        oembed(id)
                    } finally {
                        progress.incrementAndGet()
                    }
                }
            }
        }.awaitAll().filterNotNull()
    }

    private fun oembed(id: String): Track? = runCatching {
        val watch = "https://www.youtube.com/watch?v=$id"
        val url = "https://www.youtube.com/oembed".toHttpUrl().newBuilder()
            .addQueryParameter("url", watch)
            .addQueryParameter("format", "json")
            .build()
        val req = okhttp3.Request.Builder().url(url).header("User-Agent", OkDownloader.USER_AGENT).build()
        OkDownloader.client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) return@runCatching null
            val o = JSONObject(r.body?.string() ?: return@runCatching null)
            Track(
                url = watch,
                title = o.optString("title").ifEmpty { return@runCatching null },
                artist = o.optString("author_name").removeSuffix(" - Topic").trim(),
                durationSec = 0L,
                thumb = "https://i.ytimg.com/vi/$id/hqdefault.jpg",
            )
        }
    }.getOrNull()

    /** Import d'une playlist publique ou non répertoriée à partir de son lien. */
    suspend fun fromPlaylistLink(link: String, progress: AtomicInteger): Pair<String, List<Track>> =
        withContext(Dispatchers.IO) {
            val url = link.replace("music.youtube.com", "www.youtube.com")
            val service = ServiceList.YouTube
            val info = PlaylistInfo.getInfo(service, url)
            val items = ArrayList<StreamInfoItem>(info.relatedItems)
            progress.set(items.size)
            var page: Page? = info.nextPage
            while (Page.isValid(page) && items.size < 5000) {
                val more = PlaylistInfo.getMoreItems(service, url, page)
                items += more.items
                progress.set(items.size)
                page = more.nextPage
            }
            info.name to items.map { Yt.fromItem(it) }.distinctBy { it.url }
        }
}
