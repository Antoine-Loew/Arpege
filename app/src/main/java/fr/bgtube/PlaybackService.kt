package fr.bgtube

import android.app.PendingIntent
import android.content.Intent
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
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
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
    private var recordedId: String? = null
    private var autoplayJob: Job? = null

    override fun onCreate() {
        super.onCreate()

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

        val player = ExoPlayer.Builder(this)
            .setLoadControl(loadControl)
            .setMediaSourceFactory(DefaultMediaSourceFactory(this).setDataSourceFactory(dataSource))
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

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (!isPlaying) return
                ErrorLog.last = null
                // On compte une écoute quand le son démarre vraiment (pas quand on zappe avant)
                val item = player.currentMediaItem ?: return
                if (item.mediaId != recordedId) {
                    recordedId = item.mediaId
                    Library.recordPlay(item.toTrack())
                }
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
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
    }

    /** bgtube://play?u=<lien YouTube>  ->  vrai lien audio (appelé sur le thread de chargement). */
    private fun resolveLazy(spec: DataSpec): DataSpec {
        if (spec.uri.scheme != "bgtube") return spec
        val yt = spec.uri.getQueryParameter("u") ?: throw IOException("Lien invalide")
        val stream = try {
            Yt.streamUrlBlocking(yt)
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException(e.message ?: e.javaClass.simpleName, e)
        }
        return spec.withUri(Uri.parse(stream))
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

        // Une nouvelle tentative avec un lien tout neuf
        val id = item?.mediaId ?: return
        if (!retried.add(id)) return
        Yt.invalidate(id)
        scope.launch {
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
        val p = session?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        session?.run {
            player.release()
            release()
        }
        session = null
        scope.cancel()
        super.onDestroy()
    }
}
