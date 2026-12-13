package fr.bgtube

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlin.math.exp

/**
 * Recos maison, 100 % en local :
 * 1. on prend comme « graines » tes titres les plus écoutés (pondérés par la récence), les derniers
 *    écoutés et un titre liké au hasard ;
 * 2. on récupère les titres similaires que YouTube associe à chacune ;
 * 3. un titre gagne des points à chaque fois qu'il apparaît (plus il est haut, plus il en gagne),
 *    avec un bonus pour les artistes que tu écoutes beaucoup ;
 * 4. on vire ce que tu as écouté ces 3 derniers jours pour garder de la découverte.
 */
object Reco {
    private const val DAY = 86_400_000L

    private fun okDuration(t: Track) = t.durationSec <= 0 || t.durationSec in 45..900

    private fun weight(s: PlayStat, now: Long, liked: Set<String>): Double =
        s.count * exp(-(now - s.lastPlayed).toDouble() / (14 * DAY)) +
            (if (s.track.url in liked) 1.5 else 0.0)

    private fun artistPlays(): Map<String, Int> =
        Library.stats.values.groupBy { it.track.artist.lowercase() }
            .mapValues { e -> e.value.sumOf { it.count } }

    suspend fun forYou(): List<Track> = coroutineScope {
        val now = System.currentTimeMillis()
        val stats = Library.stats.values.toList()
        val likedTracks = Library.likes.tracks
        val liked = likedTracks.map { it.url }.toSet()
        if (stats.isEmpty() && likedTracks.isEmpty()) return@coroutineScope emptyList()

        val seeds = (
            stats.sortedByDescending { weight(it, now, liked) }.take(4).map { it.track } +
                stats.sortedByDescending { it.lastPlayed }.take(3).map { it.track } +
                likedTracks.shuffled().take(2)
            ).distinctBy { it.url }.take(8)

        val seedWeight = seeds.associate { t ->
            t.url to (Library.stats[t.url]?.let { weight(it, now, liked) } ?: 1.0).coerceAtLeast(0.3)
        }

        val related = seeds.map { s ->
            async { s.url to runCatching { Yt.related(s.url) }.getOrDefault(emptyList()) }
        }.awaitAll()

        val artists = artistPlays()
        val maxArtist = (artists.values.maxOrNull() ?: 1).coerceAtLeast(1)
        val exclude = stats.filter { now - it.lastPlayed < 3 * DAY }.map { it.track.url }.toSet() +
            seeds.map { it.url }

        val score = HashMap<String, Double>()
        val tracks = HashMap<String, Track>()
        for ((seedUrl, rel) in related) {
            val w = seedWeight[seedUrl] ?: 1.0
            rel.forEachIndexed { i, t ->
                if (t.url in exclude || !okDuration(t)) return@forEachIndexed
                score[t.url] = (score[t.url] ?: 0.0) + w / (1 + 0.35 * i)
                tracks.putIfAbsent(t.url, t)
            }
        }

        score.entries
            .map { e ->
                val t = tracks.getValue(e.key)
                val affinity = (artists[t.artist.lowercase()] ?: 0).toDouble() / maxArtist
                t to e.value * (1 + 0.6 * affinity)
            }
            .sortedByDescending { it.second }
            .map { it.first }
            .distinctBy { it.title.lowercase() + "|" + it.artist.lowercase() }
            .take(30)
    }

    /** Pour la lecture auto : le prochain titre à enchaîner parmi les similaires. */
    fun pickNext(candidates: List<Track>, exclude: Set<String>): Track? {
        val ok = candidates.filter { it.url !in exclude && okDuration(it) }
        if (ok.isEmpty()) return null
        val artists = artistPlays()
        // parmi les 4 premiers, on préfère un artiste que tu écoutes déjà (sinon le plus pertinent)
        return ok.take(4).maxByOrNull { artists[it.artist.lowercase()] ?: 0 }
    }
}
