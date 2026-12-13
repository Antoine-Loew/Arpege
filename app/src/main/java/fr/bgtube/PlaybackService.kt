package fr.bgtube

import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.launch

/** Dernière erreur de lecture détaillée, lue par l'écran principal (même processus). */
object ErrorLog {
    @Volatile var last: String? = null
}

/**
 * Service de lecture : continue de jouer écran éteint / app fermée,
 * avec notification et contrôles sur l'écran de verrouillage, casque Bluetooth, etc.
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {

    private var session: MediaSession? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onCreate() {
        super.onCreate()

        val http = OkHttpDataSource.Factory(OkDownloader.client)
        val withHeaders = ResolvingDataSource.Factory(http) { spec -> YtRequest.adapt(spec) }

        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(this).setDataSourceFactory(withHeaders))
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
                if (isPlaying) ErrorLog.last = null
            }
        })

        session = MediaSession.Builder(this, player)
            .setCallback(Callback())
            .build()
    }

    private val retried = HashSet<String>()

    private fun handleError(player: ExoPlayer, error: PlaybackException) {
        val item = player.currentMediaItem
        val uri = item?.localConfiguration?.uri
        val http = generateSequence<Throwable>(error) { it.cause }
            .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
            .firstOrNull()
        ErrorLog.last = buildString {
            append(error.errorCodeName.removePrefix("ERROR_CODE_"))
            if (http != null) {
                append(" · HTTP ").append(http.responseCode)
                val body = runCatching { String(http.responseBody).trim().take(80) }.getOrDefault("")
                if (body.isNotEmpty()) append(" · ").append(body)
            } else {
                generateSequence<Throwable>(error.cause) { it.cause }.lastOrNull()?.let {
                    append(" · ").append(it.javaClass.simpleName).append(": ").append(it.message?.take(80))
                }
            }
            if (uri != null) append(" · client=").append(uri.getQueryParameter("c"))
                .append(" itag=").append(uri.getQueryParameter("itag"))
        }

        // Une nouvelle tentative avec un lien tout neuf
        val id = item?.mediaId ?: return
        if (!retried.add(id)) return
        scope.launch {
            Yt.invalidate(id)
            val fresh = runCatching { Yt.resolve(id) }.getOrNull() ?: return@launch
            val idx = player.currentMediaItemIndex
            if (idx in 0 until player.mediaItemCount) {
                player.replaceMediaItem(idx, fresh)
                player.prepare()
                player.play()
            }
        }
    }

    private inner class Callback : MediaSession.Callback {
        // Si un élément arrive sans lien de flux (ex. depuis Android Auto), on le résout ici.
        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> = scope.future {
            mediaItems.mapNotNull { item ->
                if (item.localConfiguration != null) item
                else runCatching { Yt.resolve(item.mediaId) }.getOrNull()
            }.toMutableList()
        }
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
