package fr.bgtube

import android.content.Context
import android.net.ConnectivityManager
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import java.io.File

/**
 * Cache audio sur le téléphone (1 Go max, les sons les moins récemment écoutés partent en premier).
 * Un son déjà écouté (en boucle, dans une playlist rejouée, depuis l'historique…) est relu
 * depuis le cache : zéro donnée mobile, et ça marche même hors connexion s'il a été écouté en entier.
 */
@OptIn(UnstableApi::class)
object AudioCache {
    private const val MAX_BYTES = 1024L * 1024 * 1024

    @Volatile
    private var cache: SimpleCache? = null

    fun get(ctx: Context): SimpleCache = cache ?: synchronized(this) {
        cache ?: SimpleCache(
            File(ctx.applicationContext.cacheDir, "audio"),
            LeastRecentlyUsedCacheEvictor(MAX_BYTES),
            StandaloneDatabaseProvider(ctx.applicationContext),
        ).also { cache = it }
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
