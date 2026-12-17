package fr.bgtube

import android.content.Context
import android.net.ConnectivityManager
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheEvictor
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.SimpleCache
import java.io.File
import java.util.TreeSet

/**
 * Cache audio sur le téléphone (taille réglable, les sons les moins récemment écoutés partent en premier).
 * Un son déjà écouté (en boucle, dans une playlist rejouée, depuis l'historique…) est relu
 * depuis le cache : zéro donnée mobile, et ça marche même hors connexion s'il a été écouté en entier.
 */
@OptIn(UnstableApi::class)
object AudioCache {
    const val MB = 1024L * 1024
    val SIZES_MB = listOf(100, 250, 500, 1000, 2000)

    @Volatile
    private var cache: SimpleCache? = null
    private val evictor = AdjustableLruEvictor(500 * MB)

    fun get(ctx: Context): SimpleCache = cache ?: synchronized(this) {
        cache ?: run {
            evictor.maxBytes = Library.cacheMb * MB
            SimpleCache(
                File(ctx.applicationContext.cacheDir, "audio"),
                evictor,
                StandaloneDatabaseProvider(ctx.applicationContext),
            ).also { cache = it }
        }
    }

    /** Change la taille max ; si le cache dépasse, les plus vieux sons sont supprimés tout de suite. */
    fun setMaxMb(ctx: Context, mb: Int) {
        evictor.maxBytes = mb * MB
        val c = get(ctx)
        synchronized(c) { evictor.evict(c, 0) }
    }

    /** Supprime tout ce qui est en cache pour un titre (clé = lien du titre). */
    fun removeTrack(key: String) {
        runCatching { get(App.ctx).removeResource(key) }
    }

    fun sizeBytes(ctx: Context): Long = runCatching { get(ctx).cacheSpace }.getOrDefault(0L)

    fun clear(ctx: Context) {
        val c = get(ctx)
        c.keys.toList().forEach { runCatching { c.removeResource(it) } }
    }
}

/** État du réseau : en 4G/5G (réseau facturé à l'usage) on peut économiser les données. */
object Net {
    fun isMetered(): Boolean = runCatching {
        App.ctx.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered
    }.getOrDefault(true)
}

/** Comme le LeastRecentlyUsedCacheEvictor de Media3, mais avec une taille modifiable à chaud. */
@OptIn(UnstableApi::class)
class AdjustableLruEvictor(@Volatile var maxBytes: Long) : CacheEvictor {
    private val spans = TreeSet<CacheSpan>(
        compareBy<CacheSpan> { it.lastTouchTimestamp }.thenComparator { a, b -> a.compareTo(b) }
    )
    private var currentSize = 0L

    override fun requiresCacheSpanTouches() = true

    override fun onCacheInitialized() {}

    override fun onStartFile(cache: Cache, key: String, position: Long, length: Long) {
        if (length != C.LENGTH_UNSET.toLong()) evict(cache, length)
    }

    override fun onSpanAdded(cache: Cache, span: CacheSpan) {
        spans.add(span)
        currentSize += span.length
        evict(cache, 0)
    }

    override fun onSpanRemoved(cache: Cache, span: CacheSpan) {
        spans.remove(span)
        currentSize -= span.length
    }

    override fun onSpanTouched(cache: Cache, oldSpan: CacheSpan, newSpan: CacheSpan) {
        onSpanRemoved(cache, oldSpan)
        onSpanAdded(cache, newSpan)
    }

    fun evict(cache: Cache, required: Long) {
        while (currentSize + required > maxBytes && spans.isNotEmpty()) {
            cache.removeSpan(spans.first())
        }
    }
}
