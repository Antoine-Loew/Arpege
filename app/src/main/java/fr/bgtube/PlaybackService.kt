package fr.bgtube

import android.app.PendingIntent
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.IOException

/** Erreur définitive (vidéo indisponible, aucun flux…) : inutile de réessayer en boucle. */
open class FatalPlaybackIOException(msg: String, cause: Throwable? = null) : IOException(msg, cause)

/** YouTube bloque temporairement ce réseau (vérification anti-robot / trop de requêtes). */
class YouTubeBlockedException(msg: String, cause: Throwable? = null) : FatalPlaybackIOException(msg, cause)

/**
 * Pertes de réseau : on réessaie longtemps (≈ 15 min, toutes les 5 s) au lieu d'abandonner au bout de
 * quelques secondes. Un refus de YouTube (4xx) ou une vidéo indisponible arrête tout de suite :
 * le service réessaie alors avec un lien neuf.
 */
@OptIn(UnstableApi::class)
class NetworkTolerantPolicy : DefaultLoadErrorHandlingPolicy() {
    override fun getRetryDelayMsFor(info: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        val chain = generateSequence<Throwable>(info.exception) { it.cause }.toList()
        if (chain.any { it is FatalPlaybackIOException }) return C.TIME_UNSET
        val http = chain.filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()
        if (http != null && http.responseCode in 400..499) return C.TIME_UNSET
        if (super.getRetryDelayMsFor(info) == C.TIME_UNSET) return C.TIME_UNSET
        return minOf(info.errorCount * 1_000L, 5_000L)
    }

    override fun getMinimumLoadableRetryCount(dataType: Int) = 180
}

/** Dernière erreur de lecture détaillée, lue par l'écran principal (même processus). */
object ErrorLog {
    @Volatile var last: String? = null
}

/**
 * Service de lecture : continue de jouer écran éteint / app fermée,
 * avec notification (barre du haut), écran de verrouillage, casque Bluetooth, etc.
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {

    private var session: MediaSession? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val retried = HashSet<String>()
    private var consecutiveFailures = 0
    private val decoderRetries = HashMap<String, Int>()
    private var recordedId: String? = null
    private var autoplayJob: Job? = null
    private val main = Handler(Looper.getMainLooper())
    private var netCallback: ConnectivityManager.NetworkCallback? = null

    override fun onCreate() {
        super.onCreate()
        Diag.log("service", "démarrage du service de lecture")

        // Notification avec notre icône dans la barre d'état
        setMediaNotificationProvider(
            DefaultMediaNotificationProvider.Builder(this).build().apply {
                setSmallIcon(R.drawable.ic_notif)
            }
        )

        // Réseau : même client que l'extraction (même IP) + résolution paresseuse des liens
        val http = OkHttpDataSource.Factory(OkDownloader.client)
        val network = ResolvingDataSource.Factory(http) { spec -> YtRequest.adapt(resolveLazy(spec)) }
        // Cache devant le réseau, indexé par titre (pas par lien de flux, qui change) :
        // un son déjà téléchargé est relu depuis le téléphone, sans même redemander de lien à YouTube.
        val dataSource = CacheDataSource.Factory()
            .setCache(AudioCache.get(this))
            .setUpstreamDataSourceFactory(network)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

        // Tampon large : le morceau (et le début du suivant) est téléchargé d'un coup dès que possible,
        // au lieu d'au fil de l'eau. En 4G, une coupure de quelques secondes ne s'entend plus.
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ 5 * 60_000,
                /* maxBufferMs = */ 10 * 60_000,
                /* bufferForPlaybackMs = */ 1_500,
                /* bufferForPlaybackAfterRebufferMs = */ 3_000,
            )
            .setTargetBufferBytes(48 * 1024 * 1024)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        // Décodeur audio : mode synchrone (le mode asynchrone provoque des « releaseOutputBuffer… Released state »
        // sur certains téléphones récents) + repli automatique sur un autre décodeur s'il échoue.
        val renderers = DefaultRenderersFactory(this)
            .forceDisableMediaCodecAsynchronousQueueing()
            .setEnableDecoderFallback(true)

        val player = ExoPlayer.Builder(this, renderers)
            .setLoadControl(loadControl)
            .setMediaSourceFactory(
                DefaultMediaSourceFactory(this)
                    .setDataSourceFactory(dataSource)
                    .setLoadErrorHandlingPolicy(NetworkTolerantPolicy())
            )
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true) // pause si on débranche le casque
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()

        player.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) = handleError(player, error)

            override fun onPlaybackStateChanged(state: Int) {
                val name = when (state) {
                    Player.STATE_IDLE -> "arrêt"
                    Player.STATE_BUFFERING -> "chargement"
                    Player.STATE_READY -> "prêt"
                    Player.STATE_ENDED -> "fin de la file"
                    else -> "état $state"
                }
                Diag.log("player", "$name (titre ${player.currentMediaItemIndex + 1}/${player.mediaItemCount})")
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                Diag.log("player", if (isPlaying) "lecture" else "pause/attente")
                if (!isPlaying) return
                ErrorLog.last = null
                consecutiveFailures = 0
                player.currentMediaItem?.mediaId?.let { retried.remove(it) }
                // On compte une écoute quand le son démarre vraiment (pas quand on zappe avant)
                val item = player.currentMediaItem ?: return
                if (item.mediaId != recordedId) {
                    recordedId = item.mediaId
                    Library.recordPlay(item.toTrack())
                }
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                decoderRetries.clear()
                Diag.log("player", "titre suivant : ${mediaItem?.mediaId?.substringAfter("v=") ?: "aucun"} (raison $reason)")
                recordedId = null
                if (player.isPlaying && mediaItem != null) {
                    recordedId = mediaItem.mediaId
                    Library.recordPlay(mediaItem.toTrack())
                }
                maybeAutoplay(player)
            }
        })

        val openApp = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        session = MediaSession.Builder(this, player)
            .setSessionActivity(openApp)
            .setCallback(Callback())
            .build()

        watchNetwork(player)
    }

    /** Réseau perdu / retrouvé : on note, et au retour du réseau on relance la lecture bloquée. */
    private fun watchNetwork(player: ExoPlayer) {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                main.post {
                    Diag.log("net", "réseau disponible")
                    if (player.playerError != null && player.mediaItemCount > 0) {
                        Diag.log("player", "reprise automatique après retour du réseau")
                        player.prepare()
                    }
                }
            }

            override fun onLost(network: Network) {
                main.post { Diag.log("net", "réseau perdu") }
            }

            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = Unit
        }
        runCatching { cm.registerDefaultNetworkCallback(cb) }.onSuccess { netCallback = cb }
    }

    private fun networkUp(): Boolean = runCatching {
        val cm = getSystemService(ConnectivityManager::class.java)
        cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    }.getOrDefault(false)

    /** bgtube://play?u=<lien YouTube>  ->  vrai lien audio (appelé sur le thread de chargement). */
    private fun resolveLazy(spec: DataSpec): DataSpec {
        if (spec.uri.scheme != "bgtube") return spec
        val yt = spec.uri.getQueryParameter("u") ?: throw IOException("Lien invalide")
        val stream = try {
            Yt.streamUrlBlocking(yt)
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            // Blocage anti-robot de YouTube : temporaire. Erreur réseau enveloppée : on réessaie.
            // Le reste (vidéo supprimée, bloquée dans le pays…) est définitif pour ce titre.
            val chain = generateSequence<Throwable>(e) { it.cause }.toList()
            val msg = e.message ?: e.javaClass.simpleName
            throw when {
                chain.any { c ->
                    c.javaClass.simpleName in BLOCK_ERRORS ||
                        BLOCK_MESSAGES.any { m -> c.message?.contains(m, ignoreCase = true) == true }
                } -> YouTubeBlockedException(msg, e)
                chain.any { it is IOException } -> IOException(msg, e)
                else -> FatalPlaybackIOException(msg, e)
            }
        }
        return spec.withUri(Uri.parse(stream))
    }

    private companion object {
        // Noms (et pas classes) pour rester compatible avec toutes les versions de NewPipeExtractor
        val BLOCK_ERRORS = setOf("SignInConfirmNotBotException", "ReCaptchaException")
        // YouTube renvoie une page web (« trafic inhabituel ») au lieu des données : blocage temporaire
        val BLOCK_MESSAGES = listOf("Got HTML document", "unusual traffic", "429")
    }

    /** Lecture auto : quand on arrive au dernier titre de la file, on ajoute un son similaire. */
    private fun maybeAutoplay(player: ExoPlayer) {
        if (!Library.autoplay || player.repeatMode != Player.REPEAT_MODE_OFF) return
        val count = player.mediaItemCount
        if (count == 0 || player.currentMediaItemIndex < count - 1) return
        val current = player.currentMediaItem?.mediaId ?: return

        autoplayJob?.cancel()
        autoplayJob = scope.launch {
            val related = runCatching { Yt.related(current) }.getOrDefault(emptyList())
            val inQueue = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }.toSet()
            val dayAgo = System.currentTimeMillis() - 86_400_000L
            val recent = Library.stats.values.filter { it.lastPlayed > dayAgo }.map { it.track.url }.toSet()
            val next = Reco.pickNext(related, inQueue + recent)
                ?: Reco.pickNext(related, inQueue) // tout a déjà été écouté aujourd'hui : tant pis
                ?: return@launch
            // toujours sur le dernier titre ?
            if (player.currentMediaItem?.mediaId == current &&
                player.currentMediaItemIndex == player.mediaItemCount - 1
            ) {
                player.addMediaItem(Yt.mediaItem(next))
            }
        }
    }

    private fun handleError(player: ExoPlayer, error: PlaybackException) {
        val item = player.currentMediaItem
        val http = generateSequence<Throwable>(error) { it.cause }
            .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
            .firstOrNull()
        ErrorLog.last = buildString {
            append(error.errorCodeName.removePrefix("ERROR_CODE_"))
            if (http != null) {
                append(" · HTTP ").append(http.responseCode)
                val body = runCatching { String(http.responseBody).trim().take(80) }.getOrDefault("")
                if (body.isNotEmpty()) append(" · ").append(body)
                http.dataSpec.uri.getQueryParameter("c")?.let { append(" · client=").append(it) }
            } else {
                generateSequence<Throwable>(error.cause) { it.cause }.lastOrNull()?.let {
                    append(" · ").append(it.javaClass.simpleName).append(": ").append(it.message?.take(100))
                }
            }
        }

        Diag.log("erreur", ErrorLog.last ?: error.errorCodeName)

        // Erreur du décodeur / de la sortie audio du téléphone (pas du réseau ni de YouTube) :
        // on reprend là où on en était, jusqu'à 3 fois pour ce titre, avant de passer au suivant.
        val audioPipelineError = error.errorCode in 4000..4999 || error.errorCode in 5000..5999
        val failingId = item?.mediaId
        if (audioPipelineError && failingId != null) {
            val attempt = (decoderRetries[failingId] ?: 0) + 1
            decoderRetries[failingId] = attempt
            if (attempt <= 3) {
                val index = player.currentMediaItemIndex
                val position = player.currentPosition
                Diag.log("player", "décodeur audio en erreur : reprise à ${position / 1000} s (essai $attempt/3)")
                main.postDelayed({
                    if (player.playerError != null) {
                        player.seekTo(index, position)
                        player.prepare()
                        player.play()
                    }
                }, 500)
                return
            }
        }

        // Problème de réseau : pas la peine de griller la nouvelle tentative, on attend le retour du réseau
        val networkError = error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
        if (networkError) {
            if (networkUp()) main.postDelayed({ if (player.playerError != null) player.prepare() }, 5_000)
            return
        }

        val id = item?.mediaId ?: return

        // YouTube bloque ce réseau pour un moment : inutile de faire défiler la file, on patiente
        if (generateSequence<Throwable>(error) { it.cause }.any { it is YouTubeBlockedException }) {
            ErrorLog.last = "YouTube bloque temporairement les lectures depuis ce réseau. " +
                "Nouvel essai automatique dans 1 min (ou change de réseau, Wi-Fi ↔ 4G)."
            Diag.log("erreur", "YouTube bloque ce réseau (anti-robot) : nouvel essai dans 1 min")
            main.postDelayed({
                if (player.playerError != null) {
                    Yt.invalidate(id)
                    player.prepare()
                }
            }, 60_000)
            return
        }

        // 1re fois : nouvelle tentative avec un lien tout neuf (un refus de YouTube est parfois passager)
        if (retried.add(id)) {
            Diag.log("player", "nouvelle tentative avec un lien neuf")
            Yt.invalidate(id)
            main.postDelayed({
                if (player.playerError != null && player.currentMediaItem?.mediaId == id) {
                    player.prepare()
                    player.play()
                }
            }, 1_500)
            return
        }

        // 2e fois : YouTube refuse ce format précis (403) ? On essaie un autre format du même titre.
        val refusedItag = generateSequence<Throwable>(error) { it.cause }
            .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
            .firstOrNull { it.responseCode == 403 }
            ?.dataSpec?.uri?.getQueryParameter("itag")?.toIntOrNull()
        if (refusedItag != null && Yt.refuseFormat(id, refusedItag)) {
            Diag.log("player", "format $refusedItag refusé par YouTube (403) : essai d'un autre format")
            main.postDelayed({
                if (player.playerError != null && player.currentMediaItem?.mediaId == id) {
                    player.prepare()
                    player.play()
                }
            }, 1_000)
            return
        }

        // Sinon : le titre est vraiment illisible (bloqué, supprimé…) → on le retire et on enchaîne,
        // au lieu de laisser la musique coupée.
        skipBroken(player, id)
    }

    private fun skipBroken(player: ExoPlayer, id: String) {
        consecutiveFailures++
        if (consecutiveFailures > 5) {
            Diag.log("player", "5 titres illisibles d'affilée : arrêt (réseau ou YouTube bloque ?)")
            return
        }
        Diag.log("player", "titre illisible (${id.substringAfter("v=")}) : on passe au suivant")
        val others = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }.filter { it != id }
        if (player.hasNextMediaItem()) {
            player.seekToNextMediaItem()
            player.prepare()
            player.play()
            return
        }
        // C'était le dernier : on enchaîne sur un son similaire (à partir d'un titre qui, lui, marche)
        scope.launch {
            val seed = others.lastOrNull() ?: Library.recent().firstOrNull { it.track.url != id }?.track?.url
                ?: return@launch
            val related = runCatching { Yt.related(seed) }.getOrDefault(emptyList())
            val queue = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }.toSet()
            val next = Reco.pickNext(related, queue + id + Library.stats.keys) ?: Reco.pickNext(related, queue + id)
                ?: return@launch
            player.addMediaItem(Yt.mediaItem(next))
            player.seekTo(player.mediaItemCount - 1, 0)
            player.prepare()
            player.play()
        }
    }

    private inner class Callback : MediaSession.Callback {
        /**
         * Sécurité : n'importe quelle app du téléphone peut se connecter à un lecteur de musique.
         * Les apps de confiance (Arpège, l'interface système, Bluetooth…) ont tous les droits ;
         * les autres peuvent seulement piloter la lecture (play/pause/suivant), pas injecter des titres.
         */
        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            if (controller.packageName == packageName || controller.isTrusted) {
                return super.onConnect(session, controller)
            }
            val limited = MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS.buildUpon()
                .remove(Player.COMMAND_SET_MEDIA_ITEM)
                .remove(Player.COMMAND_CHANGE_MEDIA_ITEMS)
                .build()
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailablePlayerCommands(limited)
                .build()
        }

        // Les éléments venant d'ailleurs (Android Auto, montre…) sans lien : on les rend lisibles.
        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> = Futures.immediateFuture(
            mediaItems.map { if (it.localConfiguration != null) it else Yt.mediaItem(it.toTrack()) }
                .toMutableList()
        )
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        // App balayée des récents : on continue si ça joue, sinon on s'arrête.
        Diag.log("service", "app balayée des récents (lecture ${if (session?.player?.playWhenReady == true) "continue" else "arrêtée"})")
        val p = session?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        Diag.log("service", "arrêt du service de lecture")
        netCallback?.let { cb -> runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(cb) } }
        main.removeCallbacksAndMessages(null)
        session?.run {
            player.release()
            release()
        }
        session = null
        scope.cancel()
        super.onDestroy()
    }
}
