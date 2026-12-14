package fr.bgtube

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlin.math.exp

/** Un mix de recos pour un « style » que tu écoutes (façon Daily Mix). */
data class Mix(val id: String, val name: String, val subtitle: String, val tracks: List<Track>)

/**
 * Recos maison, 100 % en local.
 *
 * 1. Graines : tes titres les plus écoutés (pondérés par la récence), tes derniers sons et tes likes.
 * 2. Pour chaque graine on récupère les titres que YouTube considère comme similaires.
 * 3. On regroupe les graines par « style » : deux titres vont ensemble s'ils sont du même artiste,
 *    si l'un est dans les similaires de l'autre, ou si leurs similaires partagent assez d'artistes.
 *    => un groupe rap, un groupe chill, un groupe rock… sans avoir besoin de connaître le genre.
 * 4. Chaque groupe donne un mix : un titre marque des points à chaque fois qu'il apparaît dans les
 *    similaires des graines du groupe (plus il est haut, plus il en marque), bonus pour tes artistes.
 * 5. Le nom du mix est deviné à partir des tags YouTube des titres (rap, pop, électro…),
 *    sinon c'est le nom de l'artiste principal.
 * On retire ce que tu as écouté ces 3 derniers jours pour garder de la découverte.
 */
object Reco {
    private const val DAY = 86_400_000L
    private const val MAX_MIXES = 5

    private class Seed(val track: Track, val weight: Double, val related: List<Track>, val tags: List<String>)

    private fun okDuration(t: Track) = t.durationSec <= 0 || t.durationSec in 45..900

    private fun weight(s: PlayStat, now: Long, liked: Set<String>): Double =
        s.count * exp(-(now - s.lastPlayed).toDouble() / (14 * DAY)) +
            (if (s.track.url in liked) 1.5 else 0.0)

    private fun artistPlays(): Map<String, Int> =
        Library.stats.values.groupBy { it.track.artist.lowercase() }
            .mapValues { e -> e.value.sumOf { it.count } }

    // ---- Devinette du style à partir des tags ----

    private val genres: List<Pair<String, List<String>>> = listOf(
        "Rap" to listOf("rap", "hip hop", "hip-hop", "hiphop", "trap", "drill", "boom bap", "cloud rap", "grime"),
        "Phonk" to listOf("phonk"),
        "R&B / Soul" to listOf("r&b", "rnb", "soul", "neo soul"),
        "Pop" to listOf("pop", "k-pop", "kpop", "j-pop", "dance pop", "synthpop"),
        "Rock" to listOf("rock", "punk", "grunge", "indie rock", "alternative", "shoegaze"),
        "Metal" to listOf("metal", "metalcore", "deathcore", "hardcore"),
        "Électro" to listOf("electronic", "electro", "edm", "house", "techno", "trance", "dubstep",
            "drum and bass", "dnb", "hyperpop", "garage"),
        "Chill / Lo-fi" to listOf("lofi", "lo-fi", "chill", "chillhop", "ambient", "study"),
        "Jazz" to listOf("jazz", "bossa nova", "swing"),
        "Classique" to listOf("classical", "classique", "orchestra", "symphony", "piano"),
        "Afro / Latino" to listOf("afrobeats", "afrobeat", "amapiano", "afro", "reggaeton", "latin",
            "dancehall", "reggae", "baile funk"),
        "Variété FR" to listOf("chanson française", "variété", "chanson"),
        "Folk / Country" to listOf("folk", "country", "acoustic", "bluegrass"),
    )

    private val genreRegex = genres.map { (label, words) ->
        label to Regex(words.joinToString("|") { """\b""" + Regex.escape(it) + """\b""" }, RegexOption.IGNORE_CASE)
    }

    private fun guessGenre(seeds: List<Seed>): String? {
        val score = HashMap<String, Double>()
        for (s in seeds) {
            val text = (s.tags + s.track.title).joinToString(" | ")
            for ((label, re) in genreRegex) {
                if (re.containsMatchIn(text)) score[label] = (score[label] ?: 0.0) + s.weight
            }
        }
        return score.maxByOrNull { it.value }?.key
    }

    // ---- Calcul ----

    suspend fun mixes(): List<Mix> = coroutineScope {
        val now = System.currentTimeMillis()
        val stats = Library.stats.values.toList()
        val likedTracks = Library.likes.tracks
        val liked = likedTracks.map { it.url }.toSet()
        if (stats.isEmpty() && likedTracks.isEmpty()) return@coroutineScope emptyList()

        val candidates =
            stats.map { it.track to weight(it, now, liked) } +
                likedTracks.filter { it.url !in Library.stats }.map { it to 1.5 }
        val seedsIn = (
            candidates.sortedByDescending { it.second }.take(16) +
                stats.sortedByDescending { it.lastPlayed }.take(4).map { it.track to weight(it, now, liked) }
            ).distinctBy { it.first.url }.take(20)

        // Récupération des similaires (4 en parallèle max pour ne pas fâcher YouTube)
        val sem = Semaphore(4)
        val seeds = seedsIn.map { (t, w) ->
            async {
                sem.withPermit {
                    Seed(
                        track = t,
                        weight = w.coerceAtLeast(0.3),
                        related = runCatching { Yt.related(t.url) }.getOrDefault(emptyList()),
                        tags = runCatching { Yt.tags(t.url) }.getOrDefault(emptyList()),
                    )
                }
            }
        }.awaitAll()

        // Regroupement par style (union-find)
        val n = seeds.size
        val parent = IntArray(n) { it }
        fun find(i: Int): Int {
            var x = i
            while (parent[x] != x) {
                parent[x] = parent[parent[x]]
                x = parent[x]
            }
            return x
        }
        val artistSets = seeds.map { s ->
            (listOf(s.track.artist) + s.related.take(15).map { it.artist })
                .map { it.lowercase().trim() }.filter { it.isNotEmpty() }.toSet()
        }
        val relatedUrls = seeds.map { s -> s.related.map { it.url }.toSet() }
        for (i in 0 until n) for (j in i + 1 until n) {
            val a = seeds[i].track
            val b = seeds[j].track
            val inter = artistSets[i].intersect(artistSets[j]).size
            val union = artistSets[i].union(artistSets[j]).size.coerceAtLeast(1)
            val linked = (a.artist.isNotBlank() && a.artist.equals(b.artist, ignoreCase = true)) ||
                b.url in relatedUrls[i] || a.url in relatedUrls[j] ||
                inter.toDouble() / union >= 0.12
            if (linked) parent[find(i)] = find(j)
        }

        val groups = (0 until n).groupBy { find(it) }.values
            .map { idx -> idx.map { seeds[it] } }
            .sortedByDescending { g -> g.sumOf { it.weight } }

        // On garde les groupes significatifs (le plus gros est toujours gardé)
        val kept = groups.filterIndexed { i, g -> i == 0 || g.size >= 2 || g.sumOf { it.weight } >= 2.0 }
            .take(MAX_MIXES)

        val artists = artistPlays()
        val maxArtist = (artists.values.maxOrNull() ?: 1).coerceAtLeast(1)
        val exclude = stats.filter { now - it.lastPlayed < 3 * DAY }.map { it.track.url }.toSet() +
            seeds.map { it.track.url }
        val used = HashSet<String>() // un titre n'apparaît que dans un seul mix

        val usedNames = HashSet<String>()
        kept.mapIndexedNotNull { gi, group ->
            val score = HashMap<String, Double>()
            val tracks = HashMap<String, Track>()
            for (s in group) {
                s.related.forEachIndexed { i, t ->
                    if (t.url in exclude || t.url in used || !okDuration(t)) return@forEachIndexed
                    score[t.url] = (score[t.url] ?: 0.0) + s.weight / (1 + 0.35 * i)
                    tracks.putIfAbsent(t.url, t)
                }
            }
            val list = score.entries
                .map { e ->
                    val t = tracks.getValue(e.key)
                    val affinity = (artists[t.artist.lowercase()] ?: 0).toDouble() / maxArtist
                    t to e.value * (1 + 0.6 * affinity)
                }
                .sortedByDescending { it.second }
                .map { it.first }
                .distinctBy { it.title.lowercase() + "|" + it.artist.lowercase() }
                .take(25)
            if (list.size < 5) return@mapIndexedNotNull null
            used += list.map { it.url }

            val topArtists = group.sortedByDescending { it.weight }
                .map { it.track.artist }.filter { it.isNotBlank() }.distinct()
            val genre = guessGenre(group)
            var name = when {
                genre != null -> "Mix $genre"
                topArtists.isNotEmpty() -> "Mix ${topArtists.first()}"
                else -> "Mix ${gi + 1}"
            }
            if (!usedNames.add(name)) name = "$name ${gi + 1}"
            Mix(
                id = "mix$gi",
                name = name,
                subtitle = topArtists.take(3).joinToString(", ").ifEmpty { "Tes écoutes" },
                tracks = list,
            )
        }
    }

    /**
     * Découverte : des sons d'artistes que tu n'as JAMAIS écoutés, mais proches de tes goûts.
     * On part de quelques-uns de tes sons au hasard, on prend leurs similaires (1er saut), puis les
     * similaires de ceux-là (2e saut) pour aller un peu plus loin, et on ne garde que les artistes inconnus.
     */
    suspend fun discovery(): List<Track> = coroutineScope {
        val allMine = Library.stats.values.map { it.track } + Library.playlists.flatMap { it.tracks }
        if (allMine.isEmpty()) return@coroutineScope emptyList()
        val knownArtists = allMine.map { it.artist.lowercase().trim() }.toHashSet()
        val knownUrls = allMine.map { it.url }.toHashSet()
        fun fresh(t: Track) = t.url !in knownUrls && t.artist.lowercase().trim() !in knownArtists && okDuration(t)

        val pool = (Library.recent().take(30).map { it.track } + Library.likes.tracks.take(50)).distinctBy { it.url }
        val sem = Semaphore(4)
        suspend fun relatedOf(ts: List<Track>) = ts.map { t ->
            async { sem.withPermit { runCatching { Yt.related(t.url) }.getOrDefault(emptyList()) } }
        }.awaitAll()

        val hop1 = relatedOf(pool.shuffled().take(6)).flatten().filter(::fresh)
        val bridges = hop1.distinctBy { it.artist.lowercase() }.shuffled().take(6)
        val hop2 = relatedOf(bridges).flatten().filter(::fresh)

        val all = hop1 + hop2
        val freq = all.groupingBy { it.url }.eachCount()
        val perArtist = HashMap<String, Int>()
        all.distinctBy { it.url }
            .sortedByDescending { freq[it.url] ?: 0 }
            .filter { t ->
                val k = t.artist.lowercase()
                val n = perArtist[k] ?: 0
                perArtist[k] = n + 1
                n < 2 // max 2 sons par artiste pour varier
            }
            .distinctBy { it.title.lowercase() + "|" + it.artist.lowercase() }
            .take(25)
            .shuffled()
    }

    /** « Pour toi » : un peu de chaque mix, en alternance. */
    fun blend(mixes: List<Mix>, max: Int = 30): List<Track> {
        val out = ArrayList<Track>()
        var i = 0
        while (out.size < max && mixes.any { i < it.tracks.size }) {
            for (m in mixes) if (i < m.tracks.size && out.size < max) out += m.tracks[i]
            i++
        }
        return out.distinctBy { it.url }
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
